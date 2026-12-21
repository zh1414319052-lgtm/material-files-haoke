/*
 * Copyright (c) 2026 Haoke Community Optimization
 * Haoke signed client updates v2 cryptographic Ed25519 verifier and HTTPS transport.
 */

package me.zhanghai.android.files.update

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.util.encoders.Base64

object HaokeUpdateVerifier {
    const val DAY_MS = 86_400_000L
    const val AUTOMATIC_INTERVAL_MS = 60_000L
    const val MAX_ENVELOPE_BYTES = 65_536
    const val MAX_PAYLOAD_BYTES = 32_768
    const val CLOCK_SKEW_MS = 300_000L
    const val MAX_LIFETIME_MS = 2L * DAY_MS
    const val DEFAULT_TIMEOUT_MS = 12_000

    const val PRODUCTION_KEY_ID = "haoke-updates-000ef7a45a5a58d5"
    const val PRODUCTION_PUBLIC_KEY_BASE64 = "+8cSV1C+t+6GipgPi3a2zjZ4T3W/Z+tZDKzzO4tQXOY="
    val PRODUCTION_PUBLIC_KEYS: Map<String, String> = mapOf(
        PRODUCTION_KEY_ID to PRODUCTION_PUBLIC_KEY_BASE64
    )

    private val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,79}$")
    private val ANDROID_APP_ID_REGEX = Regex("^[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+$")
    private val HEX_64_REGEX = Regex("^[a-f0-9]{64}$")
    private val BASE64_REGEX = Regex("^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$")
    private val ISO_UTC_MS_REGEX = Regex("^\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z$")
    private val ANDROID_OS_REGEX = Regex("^\\d{1,3}$")
    private val FORBIDDEN_TEXT_REGEX = Regex("[\\u0000-\\u0008\\u000b\\u000c\\u000e-\\u001f\\u007f<>]")
    private val ANDROID_ARCHITECTURES = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

    fun updateFeedUrl(config: HaokeUpdateConfig): String =
        "https://haoke.org/api/client-updates/v2/${config.platform}/${urlEncode(config.applicationId)}/${config.channel}"

    fun updateReleaseUrls(config: HaokeUpdateConfig, releaseId: String): Pair<String, String> {
        val sw = urlEncode(config.softwareId)
        val plat = urlEncode(config.platform)
        val ch = urlEncode(config.channel)
        val rel = urlEncode(releaseId)
        val pageUrl = "https://haoke.org/software/$sw/releases/v2/$plat/$ch/$rel"
        val actionUrl = "https://haoke.org/api/client-updates/v2/releases/$sw/$plat/$ch/$rel/download"
        return pageUrl to actionUrl
    }

    fun buildScope(config: HaokeUpdateConfig): String {
        val identityObj = JsonValue.Obj(
            mapOf(
                "kind" to JsonValue.Str("android"),
                "certificateSha256" to JsonValue.Str(config.certificateSha256)
            )
        )
        val scopeObj = JsonValue.Obj(
            mapOf(
                "softwareId" to JsonValue.Str(config.softwareId),
                "applicationId" to JsonValue.Str(config.applicationId),
                "platform" to JsonValue.Str(config.platform),
                "channel" to JsonValue.Str(config.channel),
                "identity" to identityObj
            )
        )
        return "haoke-updates:v2:" + HaokeStrictJson.canonical(scopeObj)
    }

    fun validateConfig(config: HaokeUpdateConfig, device: HaokeDeviceInfo) {
        requireCheck(
            config.platform == "Android" &&
                ID_REGEX.matches(config.softwareId) &&
                config.applicationId.length <= 128 &&
                ANDROID_APP_ID_REGEX.matches(config.applicationId) &&
                (config.channel == "stable" || config.channel == "qa"),
            "INVALID_CONFIGURATION"
        )
        requireCheck(HEX_64_REGEX.matches(config.certificateSha256), "INVALID_IDENTITY")
        requireCheck(config.publicKeys.isNotEmpty(), "MISSING_PIN")
        for (pubKey in config.publicKeys.values) {
            decodeStrictBase64(pubKey, exactLength = 32, maxBytes = 32)
        }
        requireCheck(
            device.versionCode >= 0L &&
                ANDROID_OS_REGEX.matches(device.osVersion) &&
                device.architectures.isNotEmpty() &&
                device.architectures.any { it in ANDROID_ARCHITECTURES },
            "INVALID_DEVICE"
        )
    }

    fun verifyEnvelope(
        envelopeText: String,
        config: HaokeUpdateConfig,
        device: HaokeDeviceInfo,
        checkpoint: HaokeUpdateCheckpoint? = null,
        nowMs: Long = System.currentTimeMillis()
    ): HaokeVerifiedEnvelope {
        validateConfig(config, device)
        val envelopeBytes = envelopeText.toByteArray(StandardCharsets.UTF_8)
        requireCheck(envelopeBytes.size <= MAX_ENVELOPE_BYTES, "INVALID_ENVELOPE")

        val envelope = try {
            HaokeStrictJson.parse(envelopeText) as? JsonValue.Obj
        } catch (_: Exception) {
            null
        } ?: throw HaokeUpdateError("INVALID_ENVELOPE")

        requireExactKeys(envelope, setOf("algorithm", "keyId", "payload", "signature"))
        val algorithm = (envelope.entries["algorithm"] as? JsonValue.Str)?.value
        val keyId = (envelope.entries["keyId"] as? JsonValue.Str)?.value
        val payloadB64 = (envelope.entries["payload"] as? JsonValue.Str)?.value
        val signatureB64 = (envelope.entries["signature"] as? JsonValue.Str)?.value

        requireCheck(
            algorithm == "Ed25519" && keyId != null && config.publicKeys.containsKey(keyId),
            "UNTRUSTED_KEY"
        )
        val payloadBytes = decodeStrictBase64(payloadB64, exactLength = null, maxBytes = MAX_PAYLOAD_BYTES)
        val signatureBytes = decodeStrictBase64(signatureB64, exactLength = 64, maxBytes = 64)
        val publicKeyBytes = decodeStrictBase64(
            config.publicKeys.getValue(keyId!!),
            exactLength = 32,
            maxBytes = 32
        )

        val verified = try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(publicKeyBytes, 0))
            signer.update(payloadBytes, 0, payloadBytes.size)
            signer.verifySignature(signatureBytes)
        } catch (_: Exception) {
            throw HaokeUpdateError("CRYPTO_UNAVAILABLE")
        }
        requireCheck(verified, "INVALID_SIGNATURE")

        // Interpret payload strictly AFTER exact decoded byte sequence passes Ed25519 verification.
        val payloadJsonText = decodeStrictUtf8(payloadBytes)
        val payloadObj = try {
            HaokeStrictJson.parse(payloadJsonText) as? JsonValue.Obj
        } catch (_: Exception) {
            null
        } ?: throw HaokeUpdateError("INVALID_PAYLOAD")

        requireExactKeys(
            payloadObj,
            setOf(
                "schemaVersion", "platform", "softwareId", "applicationId", "channel",
                "identity", "revision", "issuedAt", "expiresAt", "status", "release"
            )
        )

        val schemaVersion = (payloadObj.entries["schemaVersion"] as? JsonValue.IntNum)?.value
        requireCheck(schemaVersion == 2L, "UNKNOWN_SCHEMA")

        val platform = (payloadObj.entries["platform"] as? JsonValue.Str)?.value
        val softwareId = (payloadObj.entries["softwareId"] as? JsonValue.Str)?.value
        val applicationId = (payloadObj.entries["applicationId"] as? JsonValue.Str)?.value
        val channel = (payloadObj.entries["channel"] as? JsonValue.Str)?.value
        requireCheck(
            platform == config.platform &&
                softwareId == config.softwareId &&
                applicationId == config.applicationId &&
                channel == config.channel,
            "IDENTITY_MISMATCH"
        )

        val identityObj = payloadObj.entries["identity"] as? JsonValue.Obj
            ?: throw HaokeUpdateError("INVALID_IDENTITY")
        requireExactKeys(identityObj, setOf("kind", "certificateSha256"))
        val identityKind = (identityObj.entries["kind"] as? JsonValue.Str)?.value
        val identityCert = (identityObj.entries["certificateSha256"] as? JsonValue.Str)?.value
        requireCheck(
            identityKind == "android" && identityCert != null && HEX_64_REGEX.matches(identityCert),
            "INVALID_IDENTITY"
        )
        requireCheck(identityCert == config.certificateSha256, "IDENTITY_MISMATCH")

        val revision = (payloadObj.entries["revision"] as? JsonValue.IntNum)?.value
            ?: throw HaokeUpdateError("INVALID_STATE")
        val status = (payloadObj.entries["status"] as? JsonValue.Str)?.value
            ?: throw HaokeUpdateError("INVALID_STATE")
        requireCheck(
            revision >= 0L && (status == "none" || status == "published" || status == "withdrawn"),
            "INVALID_STATE"
        )

        val issuedAtStr = (payloadObj.entries["issuedAt"] as? JsonValue.Str)?.value
        val expiresAtStr = (payloadObj.entries["expiresAt"] as? JsonValue.Str)?.value
        val issuedMs = parseStrictIsoUtcMs(issuedAtStr)
        val expiresMs = parseStrictIsoUtcMs(expiresAtStr)
        requireCheck(
            issuedMs <= nowMs + CLOCK_SKEW_MS &&
                expiresMs > nowMs &&
                expiresMs > issuedMs &&
                (expiresMs - issuedMs) <= MAX_LIFETIME_MS,
            "EXPIRED_OR_FUTURE"
        )

        val releaseVal = payloadObj.entries["release"] ?: throw HaokeUpdateError("INVALID_STATE")
        val availability: HaokeUpdateAvailability
        val parsedRelease: HaokeUpdateRelease?

        if (status != "published") {
            requireCheck(
                releaseVal is JsonValue.Null &&
                    (if (status == "none") revision == 0L else revision > 0L),
                "INVALID_STATE"
            )
            parsedRelease = null
            availability = if (status == "none") {
                HaokeUpdateAvailability.NONE
            } else {
                HaokeUpdateAvailability.WITHDRAWN
            }
        } else {
            requireCheck(revision > 0L, "INVALID_STATE")
            val relObj = releaseVal as? JsonValue.Obj ?: throw HaokeUpdateError("INVALID_FIELDS")
            requireExactKeys(
                relObj,
                setOf(
                    "releaseId", "softwareId", "versionCode", "versionName",
                    "publishedAt", "notes", "pageUrl", "artifact"
                )
            )
            val releaseId = (relObj.entries["releaseId"] as? JsonValue.Str)?.value
            val relSoftwareId = (relObj.entries["softwareId"] as? JsonValue.Str)?.value
            val relVersionCode = (relObj.entries["versionCode"] as? JsonValue.IntNum)?.value
            val relVersionName = (relObj.entries["versionName"] as? JsonValue.Str)?.value
            val publishedAt = (relObj.entries["publishedAt"] as? JsonValue.Str)?.value
            requireCheck(
                releaseId != null && ID_REGEX.matches(releaseId) &&
                    relSoftwareId == config.softwareId &&
                    relVersionCode != null && relVersionCode >= 1L &&
                    isPlainText(relVersionName, maxLen = 80) &&
                    relVersionName!!.trim().isNotEmpty(),
                "INVALID_RELEASE"
            )
            val publishedMs = parseStrictIsoUtcMs(publishedAt)
            requireCheck(publishedMs <= issuedMs + CLOCK_SKEW_MS, "INVALID_TIME")

            val notesObj = relObj.entries["notes"] as? JsonValue.Obj
                ?: throw HaokeUpdateError("INVALID_FIELDS")
            requireExactKeys(notesObj, setOf("zh", "en"))
            val notesZh = (notesObj.entries["zh"] as? JsonValue.Str)?.value
            val notesEn = (notesObj.entries["en"] as? JsonValue.Str)?.value
            requireCheck(isPlainText(notesZh) && isPlainText(notesEn), "INVALID_NOTES")

            val artObj = relObj.entries["artifact"] as? JsonValue.Obj
                ?: throw HaokeUpdateError("INVALID_FIELDS")
            requireExactKeys(
                artObj,
                setOf("distribution", "sha256", "sizeBytes", "minOS", "architectures", "actionUrl")
            )
            val pageUrl = (relObj.entries["pageUrl"] as? JsonValue.Str)?.value
            val actionUrl = (artObj.entries["actionUrl"] as? JsonValue.Str)?.value
            val (expectedPageUrl, expectedActionUrl) = updateReleaseUrls(config, releaseId!!)
            requireCheck(pageUrl == expectedPageUrl && actionUrl == expectedActionUrl, "UNTRUSTED_URL")

            val distribution = (artObj.entries["distribution"] as? JsonValue.Str)?.value
            requireCheck(distribution == "direct", "DISTRIBUTION_MISMATCH")

            val artSha256 = (artObj.entries["sha256"] as? JsonValue.Str)?.value
            val artSizeBytes = (artObj.entries["sizeBytes"] as? JsonValue.IntNum)?.value
            requireCheck(
                artSha256 != null && HEX_64_REGEX.matches(artSha256) &&
                    artSizeBytes != null && artSizeBytes >= 1L,
                "INVALID_ARTIFACT"
            )

            val minOS = (artObj.entries["minOS"] as? JsonValue.Str)?.value
            requireCheck(minOS != null && ANDROID_OS_REGEX.matches(minOS), "INVALID_OS_VERSION")

            val archArr = artObj.entries["architectures"] as? JsonValue.Arr
                ?: throw HaokeUpdateError("INVALID_ARCHITECTURE")
            val archList = archArr.items.map {
                (it as? JsonValue.Str)?.value ?: throw HaokeUpdateError("INVALID_ARCHITECTURE")
            }
            requireCheck(
                archList.isNotEmpty() &&
                    archList.toSet().size == archList.size &&
                    archList.all { it in ANDROID_ARCHITECTURES },
                "INVALID_ARCHITECTURE"
            )

            parsedRelease = HaokeUpdateRelease(
                releaseId = releaseId,
                softwareId = relSoftwareId!!,
                versionCode = relVersionCode!!,
                versionName = relVersionName!!,
                publishedAt = publishedAt!!,
                notesZh = notesZh!!,
                notesEn = notesEn!!,
                pageUrl = pageUrl!!,
                artifact = HaokeUpdateArtifact(
                    distribution = distribution!!,
                    sha256 = artSha256,
                    sizeBytes = artSizeBytes,
                    minOS = minOS!!,
                    architectures = archList,
                    actionUrl = actionUrl!!
                )
            )

            val osSupported = device.osVersion.toInt() >= minOS.toInt()
            val abiSupported = device.architectures.any { it in archList }
            availability = when {
                relVersionCode <= device.versionCode -> HaokeUpdateAvailability.CURRENT
                !osSupported || !abiSupported -> HaokeUpdateAvailability.INCOMPATIBLE
                else -> HaokeUpdateAvailability.AVAILABLE
            }
        }

        // Business digest excludes hourly renewed timestamps (issuedAt, expiresAt).
        val businessEntries = payloadObj.entries.filterKeys { it != "issuedAt" && it != "expiresAt" }
        val canonicalBusiness = HaokeStrictJson.canonical(JsonValue.Obj(businessEntries))
        val digest = sha256Hex(canonicalBusiness.toByteArray(StandardCharsets.UTF_8))

        val payload = HaokeUpdatePayload(
            schemaVersion = 2,
            platform = platform!!,
            softwareId = softwareId!!,
            applicationId = applicationId!!,
            channel = channel!!,
            certificateSha256 = identityCert!!,
            revision = revision,
            issuedAt = issuedAtStr!!,
            expiresAt = expiresAtStr!!,
            expiresAtMs = expiresMs,
            status = status,
            release = parsedRelease
        )
        val nextCheckpoint = acceptCheckpoint(payload, digest, checkpoint)
        return HaokeVerifiedEnvelope(payload, availability, nextCheckpoint)
    }

    fun acceptCheckpoint(
        payload: HaokeUpdatePayload,
        digest: String,
        checkpoint: HaokeUpdateCheckpoint?
    ): HaokeUpdateCheckpoint {
        if (checkpoint != null) {
            requireCheck(
                checkpoint.revision >= 0L &&
                    HEX_64_REGEX.matches(checkpoint.digest) &&
                    checkpoint.maxVersionCode >= 0L,
                "INVALID_CHECKPOINT"
            )
            requireCheck(payload.revision >= checkpoint.revision, "REVISION_ROLLBACK")
            requireCheck(
                payload.revision != checkpoint.revision || digest == checkpoint.digest,
                "REVISION_CONTENT_CHANGED"
            )
            val release = payload.release
            if (release != null) {
                requireCheck(release.versionCode >= checkpoint.maxVersionCode, "VERSION_ROLLBACK")
            }
        }
        val nextMaxVersion = maxOf(
            checkpoint?.maxVersionCode ?: 0L,
            payload.release?.versionCode ?: 0L
        )
        return HaokeUpdateCheckpoint(
            revision = payload.revision,
            digest = digest,
            maxVersionCode = nextMaxVersion
        )
    }

    fun validateHttpsFeedUrl(url: String) {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            throw HaokeUpdateError("UNTRUSTED_URL")
        }
        requireCheck(
            uri.scheme == "https" &&
                uri.host == "haoke.org" &&
                uri.port == -1 &&
                uri.userInfo == null &&
                uri.query == null &&
                uri.fragment == null &&
                uri.rawPath?.startsWith("/api/client-updates/v2/") == true,
            "UNTRUSTED_URL"
        )
    }

    internal fun decodeStrictBase64(value: String?, exactLength: Int?, maxBytes: Int): ByteArray {
        val maxChars = ((maxBytes + 2) / 3) * 4
        requireCheck(
            value != null && value.length <= maxChars && BASE64_REGEX.matches(value),
            "INVALID_BASE64"
        )
        val decoded = try {
            Base64.decode(value!!)
        } catch (_: Exception) {
            throw HaokeUpdateError("INVALID_BASE64")
        }
        requireCheck(
            Base64.toBase64String(decoded) == value &&
                decoded.size <= maxBytes &&
                (exactLength == null || decoded.size == exactLength),
            "INVALID_BASE64"
        )
        return decoded
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw HaokeUpdateError("INVALID_UTF8")
        }
    }

    private fun parseStrictIsoUtcMs(value: String?): Long {
        requireCheck(value != null && ISO_UTC_MS_REGEX.matches(value), "INVALID_TIME")
        val instant = try {
            Instant.parse(value!!)
        } catch (_: Exception) {
            throw HaokeUpdateError("INVALID_TIME")
        }
        val formatted = DateTimeFormatter.ISO_INSTANT.format(instant)
        val canonicalFormatted = if (formatted.contains('.')) {
            formatted
        } else {
            formatted.removeSuffix("Z") + ".000Z"
        }
        requireCheck(canonicalFormatted == value, "INVALID_TIME")
        return instant.toEpochMilli()
    }

    private fun isPlainText(value: String?, maxLen: Int = 4000): Boolean =
        value != null && value.length <= maxLen && !FORBIDDEN_TEXT_REGEX.containsMatchIn(value)

    private fun requireExactKeys(obj: JsonValue.Obj, expected: Set<String>) {
        requireCheck(obj.entries.keys == expected, "INVALID_FIELDS")
    }

    private fun requireCheck(condition: Boolean, code: String) {
        if (!condition) {
            throw HaokeUpdateError(code)
        }
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(((b.toInt() ushr 4) and 0xF).toString(16))
            sb.append((b.toInt() and 0xF).toString(16))
        }
        return sb.toString()
    }
}

class HttpsHaokeEnvelopeFetcher : HaokeEnvelopeFetcher {
    override fun fetch(url: String, timeoutMs: Int, isCancelled: () -> Boolean): String {
        HaokeUpdateVerifier.validateHttpsFeedUrl(url)
        if (timeoutMs !in 1..HaokeUpdateVerifier.DEFAULT_TIMEOUT_MS) {
            throw HaokeUpdateError("INVALID_TRANSPORT")
        }
        if (isCancelled()) throw HaokeUpdateError("CANCELLED")

        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-store")
            }
            val code = connection.responseCode
            if (isCancelled()) throw HaokeUpdateError("CANCELLED")
            if (code != HttpURLConnection.HTTP_OK) {
                throw HaokeUpdateError("HTTP_REJECTED")
            }
            val contentLength = connection.contentLengthLong
            if (contentLength > HaokeUpdateVerifier.MAX_ENVELOPE_BYTES) {
                throw HaokeUpdateError("ENVELOPE_TOO_LARGE")
            }
            val buffer = ByteArray(4096)
            val output = ByteArrayOutputStream()
            connection.inputStream.use { stream ->
                while (true) {
                    if (isCancelled()) throw HaokeUpdateError("CANCELLED")
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (output.size() + read > HaokeUpdateVerifier.MAX_ENVELOPE_BYTES) {
                        throw HaokeUpdateError("ENVELOPE_TOO_LARGE")
                    }
                    output.write(buffer, 0, read)
                }
            }
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(output.toByteArray())).toString()
            } catch (_: CharacterCodingException) {
                throw HaokeUpdateError("INVALID_UTF8")
            }
        } catch (e: HaokeUpdateError) {
            throw e
        } catch (_: IOException) {
            throw HaokeUpdateError(if (isCancelled()) "CANCELLED" else "UNAVAILABLE")
        } finally {
            connection?.disconnect()
        }
    }
}
