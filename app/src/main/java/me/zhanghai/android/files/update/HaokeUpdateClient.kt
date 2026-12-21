/*
 * Copyright (c) 2026 Haoke Community Optimization
 * Stateful single-flight Haoke signed update client with lifecycle guards,
 * debounce, persistence at presentation boundary, later/ignore and bounded retries.
 */

package me.zhanghai.android.files.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

class HaokeUpdateClient(
    private val config: HaokeUpdateConfig,
    private val device: HaokeDeviceInfo,
    private val store: HaokeUpdateStore,
    private val fetcher: HaokeEnvelopeFetcher = HttpsHaokeEnvelopeFetcher(),
    private val nowProvider: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val timeoutMs: Int = HaokeUpdateVerifier.DEFAULT_TIMEOUT_MS
) {
    init {
        HaokeUpdateVerifier.validateConfig(config, device)
    }

    val scope: String = HaokeUpdateVerifier.buildScope(config)

    private val lock = Any()
    private var foreground = false
    private var canPrompt = false
    private var generation = 0L
    private var disposed = false
    private var inFlight: Flight? = null
    private var currentOffer: ActiveOffer? = null

    private class Flight(
        @Volatile var manual: Boolean,
        val generation: Long,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val deferred: CompletableDeferred<HaokeUpdateResult> = CompletableDeferred()
    )

    private data class ActiveOffer(
        val release: HaokeUpdateRelease,
        val expiresAtMs: Long,
        val generation: Long
    )

    fun setLifecycle(foreground: Boolean, canPrompt: Boolean) {
        synchronized(lock) {
            if (this.foreground != foreground || this.canPrompt != canPrompt) {
                cancelLocked()
            }
            this.foreground = foreground
            this.canPrompt = canPrompt
        }
    }

    fun cancel() {
        synchronized(lock) {
            cancelLocked()
        }
    }

    fun dispose() {
        synchronized(lock) {
            cancelLocked()
            disposed = true
        }
    }

    private fun cancelLocked() {
        generation++
        inFlight?.cancelled?.set(true)
        inFlight = null
        currentOffer = null
    }

    private fun isCurrentLocked(gen: Long): Boolean =
        !disposed && gen == generation && foreground && canPrompt

    private fun readStateLocked(): HaokeUpdateState =
        store.load(scope) ?: HaokeUpdateState(scope = scope)

    private fun isSuppressed(state: HaokeUpdateState, versionCode: Long, nowMs: Long): Boolean {
        if (state.ignoredVersionCode == versionCode) return true
        if (state.snoozedVersionCode == null || state.snoozedVersionCode == versionCode) {
            if (state.snoozedUntil > nowMs) return true
            if (state.snoozedVersionCode == versionCode && state.snoozedUntil > 0L) return false
        }
        return state.promptedVersionCode == versionCode
    }

    suspend fun check(manual: Boolean = false): HaokeUpdateResult {
        val flight: Flight
        var isOwner = false
        synchronized(lock) {
            if (disposed) return HaokeUpdateResult.Disposed
            if (!foreground || !canPrompt) return HaokeUpdateResult.Deferred
            val existing = inFlight
            if (existing != null) {
                if (manual) existing.manual = true
                flight = existing
            } else {
                currentOffer = null
                flight = Flight(manual = manual, generation = generation)
                inFlight = flight
                isOwner = true
            }
        }
        if (!isOwner) {
            return flight.deferred.await()
        }

        val result = try {
            executeFlight(flight)
        } catch (t: Throwable) {
            val code = (t as? HaokeUpdateError)?.code ?: "UNAVAILABLE"
            val stillCurrent = synchronized(lock) {
                if (inFlight === flight) currentOffer = null
                isCurrentLocked(flight.generation) && !flight.cancelled.get()
            }
            if (!stillCurrent) {
                HaokeUpdateResult.Cancelled
            } else if (flight.manual) {
                HaokeUpdateResult.Error(code)
            } else {
                HaokeUpdateResult.SilentError(code)
            }
        } finally {
            synchronized(lock) {
                if (inFlight === flight) {
                    inFlight = null
                }
            }
        }
        flight.deferred.complete(result)
        return result
    }

    private suspend fun executeFlight(flight: Flight): HaokeUpdateResult {
        val throttleResult = synchronized(lock) {
            if (!isCurrentLocked(flight.generation) || flight.cancelled.get()) {
                return@synchronized HaokeUpdateResult.Cancelled
            }
            val state = readStateLocked()
            val nowMs = nowProvider()
            val lastCheck = state.lastCheckAt
            if (!flight.manual && lastCheck != null) {
                val elapsed = nowMs - lastCheck
                if (elapsed in 0 until HaokeUpdateVerifier.AUTOMATIC_INTERVAL_MS) {
                    return@synchronized HaokeUpdateResult.Throttled(
                        HaokeUpdateVerifier.AUTOMATIC_INTERVAL_MS - elapsed
                    )
                }
            }
            store.save(scope, state.copy(lastCheckAt = nowMs))
            null
        }
        if (throttleResult != null) return throttleResult

        val feedUrl = HaokeUpdateVerifier.updateFeedUrl(config)
        val envelopeText = withContext(ioDispatcher) {
            fetcher.fetch(feedUrl, timeoutMs) {
                flight.cancelled.get() || synchronized(lock) { !isCurrentLocked(flight.generation) }
            }
        }

        val verified = HaokeUpdateVerifier.verifyEnvelope(
            envelopeText = envelopeText,
            config = config,
            device = device,
            checkpoint = null,
            nowMs = nowProvider()
        )

        return synchronized(lock) {
            if (!isCurrentLocked(flight.generation) || flight.cancelled.get()) {
                return@synchronized HaokeUpdateResult.Cancelled
            }
            val nowMs = nowProvider()
            if (verified.payload.expiresAtMs <= nowMs) {
                throw HaokeUpdateError("EXPIRED_OR_FUTURE")
            }
            val state = readStateLocked()
            val nextCheckpoint = HaokeUpdateVerifier.acceptCheckpoint(
                payload = verified.payload,
                digest = verified.checkpoint.digest,
                checkpoint = state.checkpoint
            )
            val updatedState = state.copy(checkpoint = nextCheckpoint)
            store.save(scope, updatedState)

            when (verified.availability) {
                HaokeUpdateAvailability.NONE -> HaokeUpdateResult.None
                HaokeUpdateAvailability.WITHDRAWN -> HaokeUpdateResult.Withdrawn
                HaokeUpdateAvailability.CURRENT -> HaokeUpdateResult.Current
                HaokeUpdateAvailability.INCOMPATIBLE -> HaokeUpdateResult.Incompatible
                HaokeUpdateAvailability.AVAILABLE -> {
                    val release = verified.payload.release!!
                    if (!flight.manual && isSuppressed(updatedState, release.versionCode, nowMs)) {
                        HaokeUpdateResult.Suppressed
                    } else {
                        currentOffer = ActiveOffer(
                            release = release,
                            expiresAtMs = verified.payload.expiresAtMs,
                            generation = flight.generation
                        )
                        HaokeUpdateResult.Available(release)
                    }
                }
            }
        }
    }

    private fun validOfferLocked(): ActiveOffer {
        val offer = currentOffer
        if (offer == null || !isCurrentLocked(offer.generation) || offer.expiresAtMs <= nowProvider()) {
            throw HaokeUpdateError("NO_CURRENT_OFFER")
        }
        return offer
    }

    /**
     * Must be invoked synchronously at the UI modal-open boundary.
     * Persists promptedVersionCode before showing, and rolls back if showing throws.
     */
    fun present(manual: Boolean = false, show: (HaokeUpdateRelease) -> Unit): Boolean {
        val offer: ActiveOffer
        val previous: HaokeUpdateState
        synchronized(lock) {
            offer = validOfferLocked()
            val state = readStateLocked()
            val nowMs = nowProvider()
            if (!manual && isSuppressed(state, offer.release.versionCode, nowMs)) {
                return false
            }
            previous = state
            val next = state.copy(
                promptedVersionCode = offer.release.versionCode,
                snoozedVersionCode = null,
                snoozedUntil = 0L
            )
            store.save(scope, next)
            if (currentOffer !== offer || !isCurrentLocked(offer.generation) || offer.expiresAtMs <= nowProvider()) {
                store.save(scope, previous)
                return false
            }
        }
        return try {
            show(offer.release)
            true
        } catch (t: Throwable) {
            synchronized(lock) {
                store.save(scope, previous)
            }
            throw t
        }
    }

    fun ignore() {
        synchronized(lock) {
            val offer = validOfferLocked()
            val state = readStateLocked()
            store.save(scope, state.copy(ignoredVersionCode = offer.release.versionCode))
            if (currentOffer === offer) currentOffer = null
        }
    }

    fun later() {
        synchronized(lock) {
            val offer = validOfferLocked()
            val state = readStateLocked()
            store.save(
                scope,
                state.copy(
                    snoozedVersionCode = offer.release.versionCode,
                    snoozedUntil = nowProvider() + HaokeUpdateVerifier.DAY_MS
                )
            )
            if (currentOffer === offer) currentOffer = null
        }
    }

    /**
     * Call synchronously from an explicit user click. Never downloads or installs an APK.
     */
    fun openFromUserGesture(showVersionPage: Boolean = true, openExternal: (String) -> Unit) {
        val url = synchronized(lock) {
            val offer = validOfferLocked()
            if (showVersionPage) offer.release.pageUrl else offer.release.artifact.actionUrl
        }
        openExternal(url)
    }

    companion object {
        val FOREGROUND_RETRY_DELAYS_MS = longArrayOf(60_000L, 300_000L)
    }
}
