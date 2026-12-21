/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.recyclebin

import android.os.Environment
import java.io.File
import java.io.IOException
import java.util.UUID
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.navigation.BookmarkDirectories
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import org.json.JSONArray
import org.json.JSONObject

data class RecycleBinItem(
    val id: String,
    val originalPath: String,
    val originalName: String,
    val trashedPath: String,
    val isDirectory: Boolean,
    val size: Long,
    val deletedAtMillis: Long
)

data class RecycleBinBatchResult(
    val succeededCount: Int,
    val failedNames: List<String>
)

object RecycleBinManager {
    private const val DIR_NAME = ".MaterialFilesRecycleBin"
    private const val FILES_SUBDIR = "files"
    private const val INDEX_FILE_NAME = "index.json"
    private val lock = Any()

    private fun getPrimaryTrashDir(): File {
        @Suppress("DEPRECATION")
        val externalRoot = Environment.getExternalStorageDirectory()
        val candidate = File(externalRoot, DIR_NAME)
        if ((candidate.exists() && candidate.isDirectory && candidate.canWrite()) ||
            (!candidate.exists() && candidate.mkdirs())
        ) {
            return candidate
        }
        return File(application.getExternalFilesDir(null) ?: application.filesDir, DIR_NAME).apply {
            mkdirs()
        }
    }

    private fun getFilesDir(baseDir: File): File = File(baseDir, FILES_SUBDIR).apply { mkdirs() }

    private fun getIndexFile(baseDir: File): File = File(baseDir, INDEX_FILE_NAME)

    fun isInsideRecycleBin(path: Path): Boolean {
        if (!path.isLinuxPath) {
            return false
        }
        val pathStr = path.toFile().absolutePath
        val trashPath = getPrimaryTrashDir().absolutePath
        return pathStr == trashPath || pathStr.startsWith("$trashPath/")
    }

    fun canMoveToRecycleBin(paths: Collection<Path>): Boolean {
        if (paths.isEmpty() || !Settings.RECYCLE_BIN_ENABLED.valueCompat) {
            return false
        }
        return paths.all { it.isLinuxPath && !isInsideRecycleBin(it) }
    }

    fun moveToRecycleBin(paths: List<Path>): RecycleBinBatchResult {
        synchronized(lock) {
            val baseDir = getPrimaryTrashDir()
            val filesDir = getFilesDir(baseDir)
            val items = readIndexLocked(baseDir).toMutableList()
            var succeeded = 0
            val failed = mutableListOf<String>()

            for (path in paths) {
                if (!path.isLinuxPath || isInsideRecycleBin(path)) {
                    failed.add(path.fileName?.toString() ?: path.toString())
                    continue
                }
                val sourceFile = path.toFile()
                if (!sourceFile.exists()) {
                    failed.add(sourceFile.name)
                    continue
                }
                val id = UUID.randomUUID().toString()
                val safeSuffix = sourceFile.name.replace(Regex("[^A-Za-z0-9._\\-\\u4E00-\\u9FA5]"), "_")
                    .take(64)
                val targetFile = File(filesDir, "${id}_$safeSuffix")
                val isDir = sourceFile.isDirectory
                val size = computeSizeSafe(sourceFile)
                val moved = moveFileOrDirectory(sourceFile, targetFile)
                if (moved) {
                    items.add(
                        0,
                        RecycleBinItem(
                            id = id,
                            originalPath = sourceFile.absolutePath,
                            originalName = sourceFile.name,
                            trashedPath = targetFile.absolutePath,
                            isDirectory = isDir,
                            size = size,
                            deletedAtMillis = System.currentTimeMillis()
                        )
                    )
                    BookmarkDirectories.onPathDeleted(path)
                    succeeded++
                } else {
                    targetFile.deleteRecursively()
                    failed.add(sourceFile.name)
                }
            }
            writeIndexLocked(baseDir, items)
            return RecycleBinBatchResult(succeeded, failed)
        }
    }

    fun listItems(): List<RecycleBinItem> {
        synchronized(lock) {
            val baseDir = getPrimaryTrashDir()
            purgeExpiredLocked(baseDir)
            val raw = readIndexLocked(baseDir)
            val valid = raw.filter { File(it.trashedPath).exists() }
            if (valid.size != raw.size) {
                writeIndexLocked(baseDir, valid)
            }
            return valid.sortedByDescending { it.deletedAtMillis }
        }
    }

    fun restoreItems(targets: List<RecycleBinItem>): RecycleBinBatchResult {
        synchronized(lock) {
            val baseDir = getPrimaryTrashDir()
            val items = readIndexLocked(baseDir).toMutableList()
            val targetIds = targets.map { it.id }.toSet()
            var succeeded = 0
            val failed = mutableListOf<String>()

            for (item in targets) {
                val trashedFile = File(item.trashedPath)
                if (!trashedFile.exists()) {
                    items.removeAll { it.id == item.id }
                    failed.add(item.originalName)
                    continue
                }
                val desiredTarget = File(item.originalPath)
                desiredTarget.parentFile?.mkdirs()
                val actualTarget = resolveUniqueTarget(desiredTarget)
                val moved = moveFileOrDirectory(trashedFile, actualTarget)
                if (moved) {
                    items.removeAll { it.id == item.id }
                    succeeded++
                } else {
                    failed.add(item.originalName)
                }
            }
            if (targetIds.isNotEmpty()) {
                writeIndexLocked(baseDir, items)
            }
            return RecycleBinBatchResult(succeeded, failed)
        }
    }

    fun permanentlyDelete(targets: List<RecycleBinItem>): RecycleBinBatchResult {
        synchronized(lock) {
            val baseDir = getPrimaryTrashDir()
            val items = readIndexLocked(baseDir).toMutableList()
            var succeeded = 0
            val failed = mutableListOf<String>()
            for (item in targets) {
                val trashedFile = File(item.trashedPath)
                val deleted = !trashedFile.exists() || trashedFile.deleteRecursively()
                if (deleted) {
                    items.removeAll { it.id == item.id }
                    succeeded++
                } else {
                    failed.add(item.originalName)
                }
            }
            writeIndexLocked(baseDir, items)
            return RecycleBinBatchResult(succeeded, failed)
        }
    }

    fun emptyRecycleBin(): RecycleBinBatchResult {
        val current = listItems()
        return permanentlyDelete(current)
    }

    private fun purgeExpiredLocked(baseDir: File) {
        val retentionDays = Settings.RECYCLE_BIN_RETENTION_DAYS.valueCompat
        if (retentionDays <= 0) {
            return
        }
        val cutoffMillis = System.currentTimeMillis() - retentionDays.toLong() * 24L * 3600L * 1000L
        val items = readIndexLocked(baseDir)
        val remaining = mutableListOf<RecycleBinItem>()
        var changed = false
        for (item in items) {
            if (item.deletedAtMillis < cutoffMillis) {
                File(item.trashedPath).deleteRecursively()
                changed = true
            } else {
                remaining.add(item)
            }
        }
        if (changed) {
            writeIndexLocked(baseDir, remaining)
        }
    }

    private fun resolveUniqueTarget(desired: File): File {
        if (!desired.exists()) {
            return desired
        }
        val parent = desired.parentFile ?: return desired
        val name = desired.name
        val dotIndex = name.lastIndexOf('.')
        val hasExt = dotIndex > 0 && dotIndex < name.length - 1
        val baseName = if (hasExt) name.substring(0, dotIndex) else name
        val ext = if (hasExt) name.substring(dotIndex) else ""
        var index = 1
        while (index < 10_000) {
            val candidate = File(parent, "$baseName ($index)$ext")
            if (!candidate.exists()) {
                return candidate
            }
            index++
        }
        return File(parent, "${baseName}_${System.currentTimeMillis()}$ext")
    }

    private fun moveFileOrDirectory(source: File, target: File): Boolean {
        if (source.renameTo(target)) {
            return true
        }
        return try {
            if (source.isDirectory) {
                copyDirectoryRecursively(source, target)
                source.deleteRecursively()
            } else {
                source.copyTo(target, overwrite = false)
                source.delete()
            }
        } catch (e: IOException) {
            e.printStackTrace()
            false
        }
    }

    private fun copyDirectoryRecursively(source: File, target: File) {
        if (!target.exists() && !target.mkdirs()) {
            throw IOException("Cannot create directory $target")
        }
        val children = source.listFiles() ?: return
        for (child in children) {
            val childTarget = File(target, child.name)
            if (child.isDirectory) {
                copyDirectoryRecursively(child, childTarget)
            } else {
                child.copyTo(childTarget, overwrite = false)
            }
        }
    }

    private fun computeSizeSafe(file: File): Long {
        if (!file.isDirectory) {
            return file.length()
        }
        var total = 0L
        var count = 0
        val stack = ArrayDeque<File>()
        stack.add(file)
        while (stack.isNotEmpty() && count < 20_000) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                count++
                if (child.isDirectory) {
                    stack.add(child)
                } else {
                    total += child.length()
                }
            }
        }
        return total
    }

    private fun readIndexLocked(baseDir: File): List<RecycleBinItem> {
        val indexFile = getIndexFile(baseDir)
        if (!indexFile.exists()) {
            return emptyList()
        }
        return try {
            val array = JSONArray(indexFile.readText(Charsets.UTF_8))
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    add(
                        RecycleBinItem(
                            id = obj.optString("id"),
                            originalPath = obj.optString("originalPath"),
                            originalName = obj.optString("originalName"),
                            trashedPath = obj.optString("trashedPath"),
                            isDirectory = obj.optBoolean("isDirectory"),
                            size = obj.optLong("size"),
                            deletedAtMillis = obj.optLong("deletedAtMillis")
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    private fun writeIndexLocked(baseDir: File, items: List<RecycleBinItem>) {
        val array = JSONArray()
        for (item in items) {
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("originalPath", item.originalPath)
                    put("originalName", item.originalName)
                    put("trashedPath", item.trashedPath)
                    put("isDirectory", item.isDirectory)
                    put("size", item.size)
                    put("deletedAtMillis", item.deletedAtMillis)
                }
            )
        }
        val indexFile = getIndexFile(baseDir)
        val tmpFile = File(baseDir, "$INDEX_FILE_NAME.tmp")
        try {
            tmpFile.writeText(array.toString(), Charsets.UTF_8)
            if (!tmpFile.renameTo(indexFile)) {
                indexFile.writeText(array.toString(), Charsets.UTF_8)
                tmpFile.delete()
            }
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }
}
