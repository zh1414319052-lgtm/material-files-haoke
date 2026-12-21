/*
 * Copyright (c) 2026 Haoke Community Optimization
 * Android runtime owner and Glacial Frosted Glass UI presenter for Haoke signed updates.
 */

package me.zhanghai.android.files.update

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.PackageInfoCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.lang.ref.WeakReference
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppLocaleHelper
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

object HaokeUpdateManager {
    private const val PREFS_NAME = "haoke_signed_client_updates_v2"
    private const val MAX_FOREGROUND_RETRIES = 2

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var client: HaokeUpdateClient? = null
    private var activeCheckJob: Job? = null
    private var activeDialog: AlertDialog? = null
    private var retryRunnable: Runnable? = null
    private var retryAttemptCount = 0
    private var homeActivityRef: WeakReference<AppCompatActivity>? = null

    private fun getOrCreateClient(context: Context): HaokeUpdateClient? {
        client?.let { return it }
        synchronized(this) {
            client?.let { return it }
            val appContext = context.applicationContext
            val certSha256 = readInstalledSigningCertSha256(appContext) ?: return null
            val versionCode = readInstalledVersionCode(appContext)
            val abis = Build.SUPPORTED_ABIS.filter { it.isNotBlank() }.ifEmpty { listOf("arm64-v8a") }
            val config = HaokeUpdateConfig(
                softwareId = BuildConfig.HAOKE_SOFTWARE_ID,
                applicationId = appContext.packageName,
                platform = "Android",
                channel = BuildConfig.HAOKE_UPDATE_CHANNEL,
                certificateSha256 = certSha256,
                publicKeys = HaokeUpdateVerifier.PRODUCTION_PUBLIC_KEYS
            )
            val device = HaokeDeviceInfo(
                versionCode = versionCode,
                osVersion = Build.VERSION.SDK_INT.toString(),
                architectures = abis
            )
            val store = SharedPreferencesHaokeUpdateStore(
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            )
            return try {
                HaokeUpdateClient(config = config, device = device, store = store)
                    .also { client = it }
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * Triggered only on a settled foreground home route (never during search/pick/edit/background).
     */
    fun onHomeForegroundChanged(activity: AppCompatActivity, canPrompt: Boolean) {
        val updateClient = getOrCreateClient(activity) ?: return
        cancelPendingRetry()
        if (!canPrompt || activity.isFinishing || activity.isDestroyed) {
            homeActivityRef = null
            activeCheckJob?.cancel()
            activeCheckJob = null
            updateClient.setLifecycle(foreground = false, canPrompt = false)
            return
        }
        homeActivityRef = WeakReference(activity)
        retryAttemptCount = 0
        updateClient.setLifecycle(foreground = true, canPrompt = true)
        launchAutomaticCheck(updateClient)
    }

    fun checkManually(activity: AppCompatActivity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val updateClient = getOrCreateClient(activity)
        if (updateClient == null) {
            activity.showToast(R.string.haoke_update_check_failed)
            return
        }
        cancelPendingRetry()
        activity.showToast(R.string.haoke_update_checking)
        updateClient.setLifecycle(foreground = true, canPrompt = true)
        activeCheckJob?.cancel()
        activeCheckJob = mainScope.launch {
            val result = updateClient.check(manual = true)
            if (activity.isFinishing || activity.isDestroyed) return@launch
            when (result) {
                is HaokeUpdateResult.Available -> {
                    presentUpdateDialog(activity, updateClient, manual = true)
                }
                HaokeUpdateResult.Current,
                HaokeUpdateResult.None,
                HaokeUpdateResult.Withdrawn,
                HaokeUpdateResult.Incompatible -> {
                    activity.showToast(R.string.haoke_update_up_to_date)
                }
                is HaokeUpdateResult.Error,
                is HaokeUpdateResult.SilentError -> {
                    activity.showToast(R.string.haoke_update_check_failed)
                }
                else -> Unit
            }
        }
    }

    private fun launchAutomaticCheck(updateClient: HaokeUpdateClient) {
        activeCheckJob?.cancel()
        activeCheckJob = mainScope.launch {
            val result = updateClient.check(manual = false)
            val activity = homeActivityRef?.get() ?: return@launch
            if (activity.isFinishing || activity.isDestroyed) return@launch
            when (result) {
                is HaokeUpdateResult.Available -> {
                    retryAttemptCount = 0
                    presentUpdateDialog(activity, updateClient, manual = false)
                }
                is HaokeUpdateResult.SilentError -> {
                    scheduleBoundedForegroundRetry(updateClient)
                }
                is HaokeUpdateResult.Throttled -> {
                    scheduleBoundedForegroundRetry(
                        updateClient,
                        explicitDelayMs = result.retryAfterMs.coerceAtLeast(1_000L)
                    )
                }
                else -> {
                    retryAttemptCount = 0
                }
            }
        }
    }

    private fun scheduleBoundedForegroundRetry(
        updateClient: HaokeUpdateClient,
        explicitDelayMs: Long? = null
    ) {
        if (retryAttemptCount >= MAX_FOREGROUND_RETRIES) return
        val baseDelay = HaokeUpdateClient.FOREGROUND_RETRY_DELAYS_MS[retryAttemptCount]
        val delayMs = explicitDelayMs?.coerceAtLeast(baseDelay) ?: baseDelay
        retryAttemptCount++
        cancelPendingRetry()
        val runnable = Runnable {
            val activity = homeActivityRef?.get() ?: return@Runnable
            if (activity.isFinishing || activity.isDestroyed) return@Runnable
            launchAutomaticCheck(updateClient)
        }
        retryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelPendingRetry() {
        retryRunnable?.let { mainHandler.removeCallbacks(it) }
        retryRunnable = null
    }

    private fun presentUpdateDialog(
        activity: AppCompatActivity,
        updateClient: HaokeUpdateClient,
        manual: Boolean
    ) {
        if (activeDialog?.isShowing == true) return
        try {
            updateClient.present(manual = manual) { release ->
                val isZh = AppLocaleHelper.isChineseLanguage(AppLocaleHelper.resolveCurrentLocale(activity))
                val notes = (if (isZh) release.notesZh else release.notesEn)
                    .ifBlank { if (isZh) release.notesEn else release.notesZh }
                    .ifBlank { activity.getString(R.string.haoke_update_dialog_empty_notes) }
                val dialog = MaterialAlertDialogBuilder(activity)
                    .setTitle(
                        activity.getString(R.string.haoke_update_dialog_title_format, release.versionName)
                    )
                    .setMessage(notes)
                    .setPositiveButton(R.string.haoke_update_action_view) { _, _ ->
                        try {
                            updateClient.openFromUserGesture(showVersionPage = true) { url ->
                                activity.startActivitySafe(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        } catch (_: Exception) {
                            activity.startActivitySafe(Intent(Intent.ACTION_VIEW, Uri.parse(release.pageUrl)))
                        }
                    }
                    .setNegativeButton(R.string.haoke_update_action_later) { _, _ ->
                        try {
                            updateClient.later()
                        } catch (_: Exception) {
                        }
                    }
                    .setNeutralButton(R.string.haoke_update_action_ignore) { _, _ ->
                        try {
                            updateClient.ignore()
                        } catch (_: Exception) {
                        }
                    }
                    .setOnDismissListener {
                        if (activeDialog === it) {
                            activeDialog = null
                        }
                    }
                    .create()
                activeDialog = dialog
                dialog.show()
            }
        } catch (_: Exception) {
        }
    }

    private fun readInstalledVersionCode(context: Context): Long =
        try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            PackageInfoCompat.getLongVersionCode(info)
        } catch (_: Exception) {
            BuildConfig.VERSION_CODE.toLong()
        }

    private fun readInstalledSigningCertSha256(context: Context): String? =
        try {
            val pm = context.packageManager
            val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val flags = PackageManager.GET_SIGNING_CERTIFICATES
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(
                        context.packageName,
                        PackageManager.PackageInfoFlags.of(flags.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(context.packageName, flags)
                }
                val signingInfo = info.signingInfo
                val sigs = if (signingInfo != null) {
                    if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory
                    }
                } else {
                    null
                }
                sigs?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            }
            certBytes?.let { bytes ->
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                val sb = StringBuilder(digest.size * 2)
                for (b in digest) {
                    sb.append(((b.toInt() ushr 4) and 0xF).toString(16))
                    sb.append((b.toInt() and 0xF).toString(16))
                }
                sb.toString()
            }
        } catch (_: Exception) {
            null
        }
}

internal class SharedPreferencesHaokeUpdateStore(
    private val prefs: SharedPreferences
) : HaokeUpdateStore {
    override fun load(scope: String): HaokeUpdateState? {
        val raw = prefs.getString(scope, null) ?: return null
        return try {
            val obj = HaokeStrictJson.parse(raw) as? JsonValue.Obj ?: return null
            val storedScope = (obj.entries["scope"] as? JsonValue.Str)?.value ?: return null
            if (storedScope != scope) return null
            val cpObj = obj.entries["checkpoint"] as? JsonValue.Obj
            val checkpoint = if (cpObj != null) {
                HaokeUpdateCheckpoint(
                    revision = (cpObj.entries["revision"] as JsonValue.IntNum).value,
                    digest = (cpObj.entries["digest"] as JsonValue.Str).value,
                    maxVersionCode = (cpObj.entries["maxVersionCode"] as JsonValue.IntNum).value
                )
            } else {
                null
            }
            HaokeUpdateState(
                scope = storedScope,
                checkpoint = checkpoint,
                lastCheckAt = (obj.entries["lastCheckAt"] as? JsonValue.IntNum)?.value,
                promptedVersionCode = (obj.entries["promptedVersionCode"] as? JsonValue.IntNum)?.value,
                ignoredVersionCode = (obj.entries["ignoredVersionCode"] as? JsonValue.IntNum)?.value,
                snoozedVersionCode = (obj.entries["snoozedVersionCode"] as? JsonValue.IntNum)?.value,
                snoozedUntil = (obj.entries["snoozedUntil"] as? JsonValue.IntNum)?.value ?: 0L
            )
        } catch (_: Exception) {
            null
        }
    }

    override fun save(scope: String, state: HaokeUpdateState) {
        val map = LinkedHashMap<String, JsonValue>()
        map["scope"] = JsonValue.Str(state.scope)
        map["checkpoint"] = state.checkpoint?.let {
            JsonValue.Obj(
                mapOf(
                    "revision" to JsonValue.IntNum(it.revision),
                    "digest" to JsonValue.Str(it.digest),
                    "maxVersionCode" to JsonValue.IntNum(it.maxVersionCode)
                )
            )
        } ?: JsonValue.Null
        state.lastCheckAt?.let { map["lastCheckAt"] = JsonValue.IntNum(it) }
        state.promptedVersionCode?.let { map["promptedVersionCode"] = JsonValue.IntNum(it) }
        state.ignoredVersionCode?.let { map["ignoredVersionCode"] = JsonValue.IntNum(it) }
        state.snoozedVersionCode?.let { map["snoozedVersionCode"] = JsonValue.IntNum(it) }
        map["snoozedUntil"] = JsonValue.IntNum(state.snoozedUntil)
        val ok = prefs.edit().putString(scope, HaokeStrictJson.canonical(JsonValue.Obj(map))).commit()
        if (!ok) {
            throw HaokeUpdateError("STORAGE_WRITE_FAILED")
        }
    }
}
