/*
 * Copyright (c) 2026 Haoke Community Optimization
 * Haoke signed client updates v2 protocol models.
 * No private keys, telemetry, or automatic installation.
 */

package me.zhanghai.android.files.update

class HaokeUpdateError(
    val code: String,
    message: String = code
) : Exception(message)

data class HaokeUpdateConfig(
    val softwareId: String,
    val applicationId: String,
    val platform: String = "Android",
    val channel: String,
    val certificateSha256: String,
    val publicKeys: Map<String, String> = HaokeUpdateVerifier.PRODUCTION_PUBLIC_KEYS
)

data class HaokeDeviceInfo(
    val versionCode: Long,
    val osVersion: String,
    val architectures: List<String>
)

data class HaokeUpdateArtifact(
    val distribution: String,
    val sha256: String?,
    val sizeBytes: Long?,
    val minOS: String,
    val architectures: List<String>,
    val actionUrl: String
)

data class HaokeUpdateRelease(
    val releaseId: String,
    val softwareId: String,
    val versionCode: Long,
    val versionName: String,
    val publishedAt: String,
    val notesZh: String,
    val notesEn: String,
    val pageUrl: String,
    val artifact: HaokeUpdateArtifact
)

data class HaokeUpdatePayload(
    val schemaVersion: Int,
    val platform: String,
    val softwareId: String,
    val applicationId: String,
    val channel: String,
    val certificateSha256: String,
    val revision: Long,
    val issuedAt: String,
    val expiresAt: String,
    val expiresAtMs: Long,
    val status: String,
    val release: HaokeUpdateRelease?
)

data class HaokeUpdateCheckpoint(
    val revision: Long,
    val digest: String,
    val maxVersionCode: Long
)

data class HaokeUpdateState(
    val scope: String,
    val checkpoint: HaokeUpdateCheckpoint? = null,
    val lastCheckAt: Long? = null,
    val promptedVersionCode: Long? = null,
    val ignoredVersionCode: Long? = null,
    val snoozedVersionCode: Long? = null,
    val snoozedUntil: Long = 0L
)

enum class HaokeUpdateAvailability {
    NONE,
    WITHDRAWN,
    CURRENT,
    INCOMPATIBLE,
    AVAILABLE
}

data class HaokeVerifiedEnvelope(
    val payload: HaokeUpdatePayload,
    val availability: HaokeUpdateAvailability,
    val checkpoint: HaokeUpdateCheckpoint
)

sealed class HaokeUpdateResult {
    data class Available(val release: HaokeUpdateRelease) : HaokeUpdateResult()
    data object Current : HaokeUpdateResult()
    data object None : HaokeUpdateResult()
    data object Withdrawn : HaokeUpdateResult()
    data object Incompatible : HaokeUpdateResult()
    data class Throttled(val retryAfterMs: Long) : HaokeUpdateResult()
    data object Suppressed : HaokeUpdateResult()
    data object Deferred : HaokeUpdateResult()
    data object Cancelled : HaokeUpdateResult()
    data object Disposed : HaokeUpdateResult()
    data class SilentError(val code: String) : HaokeUpdateResult()
    data class Error(val code: String) : HaokeUpdateResult()
}

interface HaokeUpdateStore {
    fun load(scope: String): HaokeUpdateState?
    fun save(scope: String, state: HaokeUpdateState)
}

fun interface HaokeEnvelopeFetcher {
    @Throws(HaokeUpdateError::class)
    fun fetch(url: String, timeoutMs: Int, isCancelled: () -> Boolean): String
}
