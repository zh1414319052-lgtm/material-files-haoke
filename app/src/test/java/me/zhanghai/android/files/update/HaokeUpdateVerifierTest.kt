/*
 * Copyright (c) 2026 Haoke Community Optimization
 * Unit tests for Haoke signed client updates v2 (Ed25519 server-v2.json fixtures + lifecycle).
 */

package me.zhanghai.android.files.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.util.encoders.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HaokeUpdateVerifierTest {

    // Official server-v2.json isolated Android test fixture constants (exact server-to-client interop).
    private val testNow = 1791158400000L
    private val testKeyId = "haoke-v2-isolated-test"
    private val testPublicKeyBase64 = "8K/areUIrRnmHuxk/2IV6E2F714KSsrFl5r71luewbc="
    private val testConfig = HaokeUpdateConfig(
        softwareId = "v2-muuqbrwg-product",
        applicationId = "org.haoke.v2muuqbrwg",
        platform = "Android",
        channel = "stable",
        certificateSha256 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        publicKeys = mapOf(testKeyId to testPublicKeyBase64)
    )
    private val testDevice = HaokeDeviceInfo(
        versionCode = 5L,
        osVersion = "35",
        architectures = listOf("arm64-v8a")
    )

    private val fixtureNoneEnvelope = """
        {
          "algorithm": "Ed25519",
          "keyId": "haoke-v2-isolated-test",
          "payload": "eyJzY2hlbWFWZXJzaW9uIjoyLCJwbGF0Zm9ybSI6IkFuZHJvaWQiLCJzb2Z0d2FyZUlkIjoidjItbXV1cWJyd2ctcHJvZHVjdCIsImFwcGxpY2F0aW9uSWQiOiJvcmcuaGFva2UudjJtdXVxYnJ3ZyIsImNoYW5uZWwiOiJzdGFibGUiLCJpZGVudGl0eSI6eyJraW5kIjoiYW5kcm9pZCIsImNlcnRpZmljYXRlU2hhMjU2IjoiYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYSJ9LCJyZXZpc2lvbiI6MCwiaXNzdWVkQXQiOiIyMDI2LTEwLTA1VDAwOjAwOjAwLjAwMFoiLCJleHBpcmVzQXQiOiIyMDI2LTEwLTA2VDAwOjAwOjAwLjAwMFoiLCJzdGF0dXMiOiJub25lIiwicmVsZWFzZSI6bnVsbH0=",
          "signature": "xpwkdRUWpwBWHHIij1SeX0RcQruAEQOw/tB9z4b9AnhG8Bj2hD4O86J2fMV3I3L/mVZ/CNZzeTs5vAm+xF52AA=="
        }
    """.trimIndent()

    private val fixturePublishedEnvelope = """
        {
          "algorithm": "Ed25519",
          "keyId": "haoke-v2-isolated-test",
          "payload": "eyJzY2hlbWFWZXJzaW9uIjoyLCJwbGF0Zm9ybSI6IkFuZHJvaWQiLCJzb2Z0d2FyZUlkIjoidjItbXV1cWJyd2ctcHJvZHVjdCIsImFwcGxpY2F0aW9uSWQiOiJvcmcuaGFva2UudjJtdXVxYnJ3ZyIsImNoYW5uZWwiOiJzdGFibGUiLCJpZGVudGl0eSI6eyJraW5kIjoiYW5kcm9pZCIsImNlcnRpZmljYXRlU2hhMjU2IjoiYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYSJ9LCJyZXZpc2lvbiI6MSwiaXNzdWVkQXQiOiIyMDI2LTEwLTA1VDAwOjAwOjAwLjAwMFoiLCJleHBpcmVzQXQiOiIyMDI2LTEwLTA2VDAwOjAwOjAwLjAwMFoiLCJzdGF0dXMiOiJwdWJsaXNoZWQiLCJyZWxlYXNlIjp7InJlbGVhc2VJZCI6InJlbGVhc2UtMSIsInNvZnR3YXJlSWQiOiJ2Mi1tdXVxYnJ3Zy1wcm9kdWN0IiwidmVyc2lvbkNvZGUiOjEwLCJ2ZXJzaW9uTmFtZSI6IjEuMCIsInB1Ymxpc2hlZEF0IjoiMjAyNi0xMC0wNVQwMDowMDowMC4wMDBaIiwibm90ZXMiOnsiemgiOiLpmpTnprvmtYvor5XniYjmnKwiLCJlbiI6Iklzb2xhdGVkIHRlc3QgcmVsZWFzZSJ9LCJwYWdlVXJsIjoiaHR0cHM6Ly9oYW9rZS5vcmcvc29mdHdhcmUvdjItbXV1cWJyd2ctcHJvZHVjdC9yZWxlYXNlcy92Mi9BbmRyb2lkL3N0YWJsZS9yZWxlYXNlLTEiLCJhcnRpZmFjdCI6eyJkaXN0cmlidXRpb24iOiJkaXJlY3QiLCJzaGEyNTYiOiJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiIiwic2l6ZUJ5dGVzIjoxMjM0NTYsIm1pbk9TIjoiMjMiLCJhcmNoaXRlY3R1cmVzIjpbImFybTY0LXY4YSJdLCJhY3Rpb25VcmwiOiJodHRwczovL2hhb2tlLm9yZy9hcGkvY2xpZW50LXVwZGF0ZXMvdjIvcmVsZWFzZXMvdjItbXV1cWJyd2ctcHJvZHVjdC9BbmRyb2lkL3N0YWJsZS9yZWxlYXNlLTEvZG93bmxvYWQifX19",
          "signature": "vVmJDWXjbDwGW5hbh1F9/B8NHnDnp3b+V4KvahONou0ulCb5E+jPiXbzAj8+yqsKkNiAMdRD+wBq/OeYuC8HAQ=="
        }
    """.trimIndent()

    private val fixtureWithdrawnEnvelope = """
        {
          "algorithm": "Ed25519",
          "keyId": "haoke-v2-isolated-test",
          "payload": "eyJzY2hlbWFWZXJzaW9uIjoyLCJwbGF0Zm9ybSI6IkFuZHJvaWQiLCJzb2Z0d2FyZUlkIjoidjItbXV1cWJyd2ctcHJvZHVjdCIsImFwcGxpY2F0aW9uSWQiOiJvcmcuaGFva2UudjJtdXVxYnJ3ZyIsImNoYW5uZWwiOiJzdGFibGUiLCJpZGVudGl0eSI6eyJraW5kIjoiYW5kcm9pZCIsImNlcnRpZmljYXRlU2hhMjU2IjoiYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYSJ9LCJyZXZpc2lvbiI6MiwiaXNzdWVkQXQiOiIyMDI2LTEwLTA1VDAwOjAwOjAwLjAwMFoiLCJleHBpcmVzQXQiOiIyMDI2LTEwLTA2VDAwOjAwOjAwLjAwMFoiLCJzdGF0dXMiOiJ3aXRoZHJhd24iLCJyZWxlYXNlIjpudWxsfQ==",
          "signature": "G6oI3UXXdFllIK+Q2OiaAM/BJjsnvIm7MR48cxzEl+K6LYmIgXXv201+Mxh6wEsB779WrXrf/iJQI+SJ24msAA=="
        }
    """.trimIndent()

    private class InMemoryStore : HaokeUpdateStore {
        val map = LinkedHashMap<String, HaokeUpdateState>()
        var failNextSave = false
        override fun load(scope: String): HaokeUpdateState? = map[scope]
        override fun save(scope: String, state: HaokeUpdateState) {
            if (failNextSave) {
                failNextSave = false
                throw HaokeUpdateError("STORAGE_WRITE_FAILED")
            }
            map[scope] = state
        }
    }

    private fun generateKeyPair(): Pair<Ed25519PrivateKeyParameters, String> {
        val gen = Ed25519KeyPairGenerator()
        gen.init(Ed25519KeyGenerationParameters(SecureRandom()))
        val kp = gen.generateKeyPair()
        val priv = kp.private as Ed25519PrivateKeyParameters
        val pub = kp.public as Ed25519PublicKeyParameters
        return priv to Base64.toBase64String(pub.encoded)
    }

    private fun signEnvelope(
        priv: Ed25519PrivateKeyParameters,
        keyId: String,
        payloadJson: String
    ): String {
        val payloadBytes = payloadJson.toByteArray(StandardCharsets.UTF_8)
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(payloadBytes, 0, payloadBytes.size)
        val sig = signer.generateSignature()
        return """{"algorithm":"Ed25519","keyId":"$keyId","payload":"${Base64.toBase64String(payloadBytes)}","signature":"${Base64.toBase64String(sig)}"}"""
    }

    private fun assertErrorCode(expectedCode: String, block: () -> Unit) {
        try {
            block()
            fail("Expected HaokeUpdateError($expectedCode) but succeeded")
        } catch (e: HaokeUpdateError) {
            assertEquals(expectedCode, e.code)
        }
    }

    @Test
    fun officialServerV2AndroidFixtures_nonePublishedWithdrawn_succeedAndTrackCheckpoint() {
        val noneRes = HaokeUpdateVerifier.verifyEnvelope(
            fixtureNoneEnvelope, testConfig, testDevice, checkpoint = null, nowMs = testNow
        )
        assertEquals(HaokeUpdateAvailability.NONE, noneRes.availability)
        assertEquals(0L, noneRes.checkpoint.revision)
        assertEquals(0L, noneRes.checkpoint.maxVersionCode)
        assertNull(noneRes.payload.release)

        val pubRes = HaokeUpdateVerifier.verifyEnvelope(
            fixturePublishedEnvelope, testConfig, testDevice, checkpoint = noneRes.checkpoint, nowMs = testNow
        )
        assertEquals(HaokeUpdateAvailability.AVAILABLE, pubRes.availability)
        assertEquals(1L, pubRes.checkpoint.revision)
        assertEquals(10L, pubRes.checkpoint.maxVersionCode)
        assertEquals("1.0", pubRes.payload.release?.versionName)
        assertEquals("隔离测试版本", pubRes.payload.release?.notesZh)
        assertEquals("Isolated test release", pubRes.payload.release?.notesEn)

        val withdrawnRes = HaokeUpdateVerifier.verifyEnvelope(
            fixtureWithdrawnEnvelope, testConfig, testDevice, checkpoint = pubRes.checkpoint, nowMs = testNow
        )
        assertEquals(HaokeUpdateAvailability.WITHDRAWN, withdrawnRes.availability)
        assertEquals(2L, withdrawnRes.checkpoint.revision)
        assertEquals(10L, withdrawnRes.checkpoint.maxVersionCode)
        assertNull(withdrawnRes.payload.release)

        // Rollback back to revision 1 must be rejected.
        assertErrorCode("REVISION_ROLLBACK") {
            HaokeUpdateVerifier.verifyEnvelope(
                fixturePublishedEnvelope, testConfig, testDevice,
                checkpoint = withdrawnRes.checkpoint, nowMs = testNow
            )
        }
    }

    @Test
    fun tamperedSignature_andUntrustedKey_rejected() {
        val tampered = fixturePublishedEnvelope.replace("vVmJDW", "vVmJDX")
        assertErrorCode("INVALID_SIGNATURE") {
            HaokeUpdateVerifier.verifyEnvelope(tampered, testConfig, testDevice, nowMs = testNow)
        }
        val wrongKeyConfig = testConfig.copy(
            publicKeys = mapOf("other-key-id" to testPublicKeyBase64)
        )
        assertErrorCode("UNTRUSTED_KEY") {
            HaokeUpdateVerifier.verifyEnvelope(
                fixturePublishedEnvelope, wrongKeyConfig, testDevice, nowMs = testNow
            )
        }
    }

    @Test
    fun identityIsolation_rejectsWrongProductPackageChannelAndCert() {
        assertErrorCode("IDENTITY_MISMATCH") {
            HaokeUpdateVerifier.verifyEnvelope(
                fixturePublishedEnvelope,
                testConfig.copy(softwareId = "another-product"),
                testDevice,
                nowMs = testNow
            )
        }
        assertErrorCode("IDENTITY_MISMATCH") {
            HaokeUpdateVerifier.verifyEnvelope(
                fixturePublishedEnvelope,
                testConfig.copy(applicationId = "me.zhanghai.android.files.haoke"),
                testDevice,
                nowMs = testNow
            )
        }
        assertErrorCode("IDENTITY_MISMATCH") {
            HaokeUpdateVerifier.verifyEnvelope(
                fixturePublishedEnvelope,
                testConfig.copy(channel = "qa"),
                testDevice,
                nowMs = testNow
            )
        }
        assertErrorCode("IDENTITY_MISMATCH") {
            HaokeUpdateVerifier.verifyEnvelope(
                fixturePublishedEnvelope,
                testConfig.copy(
                    certificateSha256 = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
                ),
                testDevice,
                nowMs = testNow
            )
        }
    }

    @Test
    fun expiryFutureAndCompatibilityChecks() {
        // After expiresAt (2026-10-06T00:00:00.000Z)
        assertErrorCode("EXPIRED_OR_FUTURE") {
            HaokeUpdateVerifier.verifyEnvelope(
                fixturePublishedEnvelope, testConfig, testDevice,
                nowMs = testNow + HaokeUpdateVerifier.DAY_MS + 1_000L
            )
        }
        // More than 5 minutes before issuedAt
        assertErrorCode("EXPIRED_OR_FUTURE") {
            HaokeUpdateVerifier.verifyEnvelope(
                fixturePublishedEnvelope, testConfig, testDevice,
                nowMs = testNow - HaokeUpdateVerifier.CLOCK_SKEW_MS - 1_000L
            )
        }
        // Current version (device versionCode >= release versionCode 10)
        val currentRes = HaokeUpdateVerifier.verifyEnvelope(
            fixturePublishedEnvelope, testConfig, testDevice.copy(versionCode = 10L), nowMs = testNow
        )
        assertEquals(HaokeUpdateAvailability.CURRENT, currentRes.availability)

        // Incompatible ABI
        val badAbiRes = HaokeUpdateVerifier.verifyEnvelope(
            fixturePublishedEnvelope, testConfig,
            testDevice.copy(architectures = listOf("armeabi-v7a")),
            nowMs = testNow
        )
        assertEquals(HaokeUpdateAvailability.INCOMPATIBLE, badAbiRes.availability)

        // Incompatible OS (minOS is 23)
        val badOsRes = HaokeUpdateVerifier.verifyEnvelope(
            fixturePublishedEnvelope, testConfig,
            testDevice.copy(osVersion = "22"),
            nowMs = testNow
        )
        assertEquals(HaokeUpdateAvailability.INCOMPATIBLE, badOsRes.availability)
    }

    @Test
    fun sameRevisionContentMutation_andVersionRollback_rejected() {
        val (priv, pubB64) = generateKeyPair()
        val cfg = testConfig.copy(publicKeys = mapOf("k1" to pubB64))
        val payloadRev1A = """{"schemaVersion":2,"platform":"Android","softwareId":"v2-muuqbrwg-product","applicationId":"org.haoke.v2muuqbrwg","channel":"stable","identity":{"kind":"android","certificateSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},"revision":1,"issuedAt":"2026-10-05T00:00:00.000Z","expiresAt":"2026-10-06T00:00:00.000Z","status":"published","release":{"releaseId":"rel-1","softwareId":"v2-muuqbrwg-product","versionCode":20,"versionName":"2.0","publishedAt":"2026-10-05T00:00:00.000Z","notes":{"zh":"说明A","en":"Note A"},"pageUrl":"https://haoke.org/software/v2-muuqbrwg-product/releases/v2/Android/stable/rel-1","artifact":{"distribution":"direct","sha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","sizeBytes":100,"minOS":"23","architectures":["arm64-v8a"],"actionUrl":"https://haoke.org/api/client-updates/v2/releases/v2-muuqbrwg-product/Android/stable/rel-1/download"}}}"""
        val payloadRev1B = payloadRev1A.replace("Note A", "Note B")
        val payloadRev2LowerVer = payloadRev1A
            .replace("\"revision\":1", "\"revision\":2")
            .replace("\"versionCode\":20", "\"versionCode\":15")

        val res1 = HaokeUpdateVerifier.verifyEnvelope(
            signEnvelope(priv, "k1", payloadRev1A), cfg, testDevice, nowMs = testNow
        )
        assertErrorCode("REVISION_CONTENT_CHANGED") {
            HaokeUpdateVerifier.verifyEnvelope(
                signEnvelope(priv, "k1", payloadRev1B), cfg, testDevice,
                checkpoint = res1.checkpoint, nowMs = testNow
            )
        }
        assertErrorCode("VERSION_ROLLBACK") {
            HaokeUpdateVerifier.verifyEnvelope(
                signEnvelope(priv, "k1", payloadRev2LowerVer), cfg, testDevice,
                checkpoint = res1.checkpoint, nowMs = testNow
            )
        }
    }

    @Test
    fun clientLifecycle_debounceSnoozeIgnoreManualAndSingleFlight() = runBlocking {
        val (priv, pubB64) = generateKeyPair()
        val cfg = testConfig.copy(publicKeys = mapOf("k-life" to pubB64))
        fun buildPublishedAt(issuedIso: String, expiresIso: String): String {
            val payload = """{"schemaVersion":2,"platform":"Android","softwareId":"v2-muuqbrwg-product","applicationId":"org.haoke.v2muuqbrwg","channel":"stable","identity":{"kind":"android","certificateSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},"revision":1,"issuedAt":"$issuedIso","expiresAt":"$expiresIso","status":"published","release":{"releaseId":"release-1","softwareId":"v2-muuqbrwg-product","versionCode":10,"versionName":"1.0","publishedAt":"2026-10-05T00:00:00.000Z","notes":{"zh":"隔离测试版本","en":"Isolated test release"},"pageUrl":"https://haoke.org/software/v2-muuqbrwg-product/releases/v2/Android/stable/release-1","artifact":{"distribution":"direct","sha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","sizeBytes":123456,"minOS":"23","architectures":["arm64-v8a"],"actionUrl":"https://haoke.org/api/client-updates/v2/releases/v2-muuqbrwg-product/Android/stable/release-1/download"}}}"""
            return signEnvelope(priv, "k-life", payload)
        }

        val store = InMemoryStore()
        var clock = testNow
        var envelopeToReturn = buildPublishedAt("2026-10-05T00:00:00.000Z", "2026-10-06T00:00:00.000Z")
        var shouldFailFetch = false
        val fetchCount = AtomicInteger(0)

        val client = HaokeUpdateClient(
            config = cfg,
            device = testDevice,
            store = store,
            fetcher = HaokeEnvelopeFetcher { _, _, _ ->
                fetchCount.incrementAndGet()
                if (shouldFailFetch) throw HaokeUpdateError("UNAVAILABLE")
                envelopeToReturn
            },
            nowProvider = { clock },
            ioDispatcher = Dispatchers.Unconfined
        )

        // Background / non-promptable route defers
        assertEquals(HaokeUpdateResult.Deferred, client.check(manual = false))

        // Foreground failure -> SilentError -> recovery after debounce
        client.setLifecycle(foreground = true, canPrompt = true)
        shouldFailFetch = true
        val err = client.check(manual = false)
        assertTrue(err is HaokeUpdateResult.SilentError)
        // Within 1 min automatic check is throttled
        val throttled = client.check(manual = false)
        assertTrue(throttled is HaokeUpdateResult.Throttled)

        // Advance past 1 min debounce & recover
        clock += HaokeUpdateVerifier.AUTOMATIC_INTERVAL_MS + 1_000L
        shouldFailFetch = false
        val avail = client.check(manual = false)
        assertTrue(avail is HaokeUpdateResult.Available)

        // Present persists promptedVersionCode at modal-open boundary
        var presentedUrl: String? = null
        val shown = client.present(manual = false) { release ->
            assertEquals("1.0", release.versionName)
            client.openFromUserGesture(showVersionPage = true) { url -> presentedUrl = url }
        }
        assertTrue(shown)
        assertEquals(
            "https://haoke.org/software/v2-muuqbrwg-product/releases/v2/Android/stable/release-1",
            presentedUrl
        )
        assertEquals(10L, store.load(client.scope)?.promptedVersionCode)

        // Automatic check for same version after restart is suppressed
        clock += HaokeUpdateVerifier.AUTOMATIC_INTERVAL_MS + 1_000L
        assertEquals(HaokeUpdateResult.Suppressed, client.check(manual = false))

        // Manual check bypasses suppression & allows Later (24h snooze)
        val manualAvail = client.check(manual = true)
        assertTrue(manualAvail is HaokeUpdateResult.Available)
        client.later()
        clock += HaokeUpdateVerifier.AUTOMATIC_INTERVAL_MS + 1_000L
        assertEquals(HaokeUpdateResult.Suppressed, client.check(manual = false))

        // After 24h snooze expires, renewed signed envelope (same revision & business digest) re-arms version 10 automatically
        clock += HaokeUpdateVerifier.DAY_MS + 1_000L
        envelopeToReturn = buildPublishedAt("2026-10-06T00:00:00.000Z", "2026-10-07T00:00:00.000Z")
        val rearmed = client.check(manual = false)
        assertTrue(rearmed is HaokeUpdateResult.Available)

        // Ignore suppresses permanently for automatic checks, still bypassable manually
        client.ignore()
        clock += HaokeUpdateVerifier.AUTOMATIC_INTERVAL_MS + 1_000L
        assertEquals(HaokeUpdateResult.Suppressed, client.check(manual = false))
        assertTrue(client.check(manual = true) is HaokeUpdateResult.Available)

        // Single-flight deduplicates concurrent calls
        val latch = CountDownLatch(1)
        val callsBefore = fetchCount.get()
        val slowClient = HaokeUpdateClient(
            config = testConfig,
            device = testDevice,
            store = InMemoryStore(),
            fetcher = HaokeEnvelopeFetcher { _, _, _ ->
                fetchCount.incrementAndGet()
                latch.await(2, TimeUnit.SECONDS)
                fixturePublishedEnvelope
            },
            nowProvider = { testNow },
            ioDispatcher = Dispatchers.IO
        )
        slowClient.setLifecycle(foreground = true, canPrompt = true)
        val d1 = async { slowClient.check(manual = false) }
        val d2 = async { slowClient.check(manual = true) }
        Thread.sleep(60)
        latch.countDown()
        val r1 = d1.await()
        val r2 = d2.await()
        assertTrue(r1 is HaokeUpdateResult.Available)
        assertTrue(r2 is HaokeUpdateResult.Available)
        assertEquals(callsBefore + 1, fetchCount.get())

        // Present rollback if show throws
        val rollbackStore = InMemoryStore()
        val rollbackClient = HaokeUpdateClient(
            config = testConfig,
            device = testDevice,
            store = rollbackStore,
            fetcher = HaokeEnvelopeFetcher { _, _, _ -> fixturePublishedEnvelope },
            nowProvider = { testNow },
            ioDispatcher = Dispatchers.Unconfined
        )
        rollbackClient.setLifecycle(foreground = true, canPrompt = true)
        assertTrue(rollbackClient.check(manual = false) is HaokeUpdateResult.Available)
        try {
            rollbackClient.present(manual = false) { throw IllegalStateException("UI failed") }
            fail("Expected UI exception")
        } catch (_: IllegalStateException) {
        }
        assertNull(rollbackStore.load(rollbackClient.scope)?.promptedVersionCode)
    }

    @Test
    fun urlValidation_rejectsNonHttpsOrForeignHost() {
        assertErrorCode("UNTRUSTED_URL") {
            HaokeUpdateVerifier.validateHttpsFeedUrl(
                "http://haoke.org/api/client-updates/v2/Android/me.zhanghai.android.files.haoke/stable"
            )
        }
        assertErrorCode("UNTRUSTED_URL") {
            HaokeUpdateVerifier.validateHttpsFeedUrl(
                "https://evil.example/api/client-updates/v2/Android/me.zhanghai.android.files.haoke/stable"
            )
        }
        assertFalse(HaokeUpdateVerifier.PRODUCTION_PUBLIC_KEYS.isEmpty())
        assertNotNull(HaokeUpdateVerifier.PRODUCTION_PUBLIC_KEYS[HaokeUpdateVerifier.PRODUCTION_KEY_ID])
    }
}
