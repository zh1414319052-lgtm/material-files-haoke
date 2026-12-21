/*
 * Copyright (c) 2026 Haoke Community Edition Contributors
 * All Rights Reserved.
 */

package me.zhanghai.android.files.fileaction

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.system.exitProcess

object ShizukuApkInstaller {
    private val SPLIT_APK_EXTENSIONS = setOf("apks", "xapk", "apkm")
    private const val SERVICE_BIND_TIMEOUT_MILLIS = 15_000L

    data class InstallResult(
        val success: Boolean,
        val message: String
    )

    fun isAvailable(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun isSplitApkExtension(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in SPLIT_APK_EXTENSIONS
    }

    suspend fun install(context: Context, path: Path): InstallResult = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            return@withContext InstallResult(
                false, context.getString(R.string.shizuku_apk_installer_not_running)
            )
        }
        val granted = ensurePermission()
        if (!granted) {
            return@withContext InstallResult(
                false, context.getString(R.string.shizuku_apk_installer_permission_denied)
            )
        }
        val stageDir = File(context.cacheDir, "shizuku_apk_stage/${UUID.randomUUID()}")
        val fds = mutableListOf<ParcelFileDescriptor>()
        try {
            val apkFiles = prepareApkFiles(path, stageDir)
            if (apkFiles.isEmpty()) {
                return@withContext InstallResult(
                    false, context.getString(R.string.shizuku_apk_installer_no_apks_found)
                )
            }
            val names = Array(apkFiles.size) { index ->
                val rawName = apkFiles[index].name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                "${index}_$rawName"
            }
            val sizes = LongArray(apkFiles.size) { index -> apkFiles[index].length() }
            for (apkFile in apkFiles) {
                fds += ParcelFileDescriptor.open(apkFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            val serviceResult = runInShizukuService { service ->
                service.installApks(fds.toTypedArray(), names, sizes)
            }
            if (serviceResult == RESULT_OK) {
                InstallResult(
                    true, context.getString(R.string.shizuku_apk_installer_success, path.name)
                )
            } else {
                val detail = serviceResult.removePrefix(RESULT_ERROR_PREFIX).trim()
                InstallResult(
                    false, context.getString(R.string.shizuku_apk_installer_failed, detail)
                )
            }
        } catch (e: Throwable) {
            e.printStackTrace()
            InstallResult(
                false,
                context.getString(
                    R.string.shizuku_apk_installer_failed, e.message ?: e.javaClass.simpleName
                )
            )
        } finally {
            for (fd in fds) {
                try {
                    fd.close()
                } catch (_: IOException) {
                }
            }
            stageDir.deleteRecursively()
        }
    }

    private suspend fun ensurePermission(): Boolean {
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            return true
        }
        return suspendCancellableCoroutine { continuation ->
            val requestCode = System.identityHashCode(continuation) and 0x7FFFFFFF
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(code: Int, grantResult: Int) {
                    if (code != requestCode) {
                        return
                    }
                    Shizuku.removeRequestPermissionResultListener(this)
                    if (continuation.isActive) {
                        continuation.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                    }
                }
            }
            Shizuku.addRequestPermissionResultListener(listener)
            continuation.invokeOnCancellation {
                Shizuku.removeRequestPermissionResultListener(listener)
            }
            Shizuku.requestPermission(requestCode)
        }
    }

    @Throws(IOException::class)
    private fun prepareApkFiles(path: Path, stageDir: File): List<File> {
        val fileName = path.name
        if (!isSplitApkExtension(fileName)) {
            if (path.isLinuxPath && !path.isArchivePath) {
                val localFile = path.toFile()
                if (localFile.isFile && localFile.canRead()) {
                    return listOf(localFile)
                }
            }
            stageDir.mkdirs()
            val stagedApk = File(stageDir, "base.apk")
            path.newInputStream().use { input ->
                FileOutputStream(stagedApk).use { output ->
                    input.copyTo(output, 64 * 1024)
                }
            }
            return listOf(stagedApk)
        }

        stageDir.mkdirs()
        val extracted = mutableListOf<File>()
        var index = 0
        path.newInputStream().use { rawInput ->
            ZipInputStream(rawInput).use { zipInput ->
                while (true) {
                    val entry = zipInput.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.lowercase(Locale.ROOT).endsWith(".apk")) {
                        val safeLeaf = entry.name.substringAfterLast('/').substringAfterLast('\\')
                            .replace(Regex("[^A-Za-z0-9._-]"), "_")
                            .ifEmpty { "split_$index.apk" }
                        val outFile = File(stageDir, "${index}_$safeLeaf")
                        FileOutputStream(outFile).use { output ->
                            zipInput.copyTo(output, 64 * 1024)
                        }
                        if (outFile.length() > 0) {
                            extracted += outFile
                            index++
                        }
                    }
                    zipInput.closeEntry()
                }
            }
        }
        return extracted.sortedWith(
            compareBy<File> {
                val lower = it.name.lowercase(Locale.ROOT)
                when {
                    lower.endsWith("_base.apk") || lower == "base.apk" -> 0
                    !lower.contains("config.") && !lower.contains("split_") -> 1
                    else -> 2
                }
            }.thenBy { it.name }
        )
    }

    private suspend fun <T> runInShizukuService(
        block: (IShizukuApkInstallService) -> T
    ): T {
        val serviceArgs = Shizuku.UserServiceArgs(
            ComponentName(application, ShizukuApkInstallService::class.java)
        )
            .debuggable(BuildConfig.DEBUG)
            .daemon(false)
            .processNameSuffix("shizuku_apk_installer")
            .version(BuildConfig.VERSION_CODE)

        var boundConnection: ServiceConnection? = null
        val service = try {
            withTimeout(SERVICE_BIND_TIMEOUT_MILLIS) {
                suspendCancellableCoroutine<IShizukuApkInstallService> { continuation ->
                    val connection = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                            if (continuation.isActive) {
                                continuation.resume(
                                    IShizukuApkInstallService.Stub.asInterface(binder)
                                )
                            }
                        }

                        override fun onServiceDisconnected(name: ComponentName) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    IOException("Shizuku install service disconnected")
                                )
                            }
                        }

                        override fun onBindingDied(name: ComponentName) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    IOException("Shizuku install service binding died")
                                )
                            }
                        }

                        override fun onNullBinding(name: ComponentName) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    IOException("Shizuku install service null binding")
                                )
                            }
                        }
                    }
                    boundConnection = connection
                    Shizuku.bindUserService(serviceArgs, connection)
                    continuation.invokeOnCancellation {
                        try {
                            Shizuku.unbindUserService(serviceArgs, connection, true)
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            boundConnection?.let {
                try {
                    Shizuku.unbindUserService(serviceArgs, it, true)
                } catch (_: Throwable) {
                }
            }
            throw IOException("Timed out connecting to Shizuku install service", e)
        }
        return try {
            block(service)
        } finally {
            boundConnection?.let {
                try {
                    Shizuku.unbindUserService(serviceArgs, it, true)
                } catch (_: Throwable) {
                }
            }
        }
    }

    internal const val RESULT_OK = "OK"
    internal const val RESULT_ERROR_PREFIX = "ERR:"
}

@Keep
class ShizukuApkInstallService : IShizukuApkInstallService.Stub() {
    override fun installApks(
        apkFds: Array<ParcelFileDescriptor>?,
        apkNames: Array<String>?,
        apkSizes: LongArray?
    ): String {
        if (apkFds.isNullOrEmpty() || apkNames == null || apkSizes == null
            || apkFds.size != apkNames.size || apkFds.size != apkSizes.size) {
            return "${ShizukuApkInstaller.RESULT_ERROR_PREFIX} Invalid APK arguments"
        }
        var sessionId: String? = null
        try {
            val totalSize = apkSizes.sum()
            val createResult = runCommand(
                listOf("pm", "install-create", "-r", "-S", totalSize.toString())
            )
            if (createResult.first != 0) {
                return "${ShizukuApkInstaller.RESULT_ERROR_PREFIX} ${createResult.second}"
            }
            sessionId = SESSION_ID_REGEX.find(createResult.second)?.groupValues?.get(1)
                ?: return "${ShizukuApkInstaller.RESULT_ERROR_PREFIX} Unable to parse session id: ${createResult.second}"

            for (i in apkFds.indices) {
                val fd = apkFds[i]
                val splitName = apkNames[i].ifEmpty { "split_$i.apk" }
                val size = apkSizes[i]
                val process = ProcessBuilder(
                    "pm", "install-write", "-S", size.toString(), sessionId, splitName, "-"
                ).redirectErrorStream(true).start()
                FileInputStream(fd.fileDescriptor).use { input ->
                    process.outputStream.use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                    }
                }
                val outputText = process.inputStream.bufferedReader().use { it.readText() }.trim()
                val exitCode = process.waitFor()
                if (exitCode != 0) {
                    abandonSession(sessionId)
                    return "${ShizukuApkInstaller.RESULT_ERROR_PREFIX} $outputText"
                }
            }

            val commitResult = runCommand(listOf("pm", "install-commit", sessionId))
            return if (commitResult.first == 0 && commitResult.second.contains("Success", true)) {
                ShizukuApkInstaller.RESULT_OK
            } else {
                abandonSession(sessionId)
                "${ShizukuApkInstaller.RESULT_ERROR_PREFIX} ${commitResult.second}"
            }
        } catch (e: Throwable) {
            sessionId?.let { abandonSession(it) }
            return "${ShizukuApkInstaller.RESULT_ERROR_PREFIX} ${e.message ?: e.javaClass.simpleName}"
        } finally {
            for (fd in apkFds) {
                try {
                    fd.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    private fun runCommand(command: List<String>): Pair<Int, String> {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        val exitCode = process.waitFor()
        return exitCode to output
    }

    private fun abandonSession(sessionId: String) {
        try {
            ProcessBuilder("pm", "install-abandon", sessionId)
                .redirectErrorStream(true)
                .start()
                .waitFor()
        } catch (_: Throwable) {
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (super.onTransact(code, data, reply, flags)) {
            return true
        }
        return if (code == TRANSACTION_destroy) {
            exitProcess(0)
        } else {
            false
        }
    }

    companion object {
        private val SESSION_ID_REGEX = Regex("\\[(\\d+)]")

        @Suppress("ConstPropertyName")
        @SuppressLint("RestrictedApi")
        private const val TRANSACTION_destroy = ShizukuApiConstants.USER_SERVICE_TRANSACTION_destroy
    }
}
