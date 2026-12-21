/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storageanalysis

import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class ScanProgress(
    val scannedFiles: Int,
    val scannedBytes: Long,
    val stage: ScanStage
)

enum class ScanStage {
    WALKING,
    HASHING_DUPLICATES,
    DONE
}

data class DirectoryEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val fileCount: Int
)

data class LargeFileEntry(
    val path: String,
    val name: String,
    val size: Long,
    val lastModified: Long
)

data class DuplicateGroup(
    val sha256: String,
    val fileSize: Long,
    val files: List<LargeFileEntry>
) {
    val reclaimableBytes: Long
        get() = fileSize * (files.size - 1).coerceAtLeast(0)
}

data class StorageAnalysisResult(
    val rootPath: String,
    val totalScannedBytes: Long,
    val totalScannedFiles: Int,
    val childrenByParent: Map<String, List<DirectoryEntry>>,
    val allLargeCandidateFiles: List<LargeFileEntry>,
    val duplicateGroups: List<DuplicateGroup>
)

object StorageAnalyzer {
    private const val MIN_DUPLICATE_SIZE = 4 * 1024L
    private const val LARGE_CANDIDATE_FLOOR = 10 * 1024 * 1024L
    private const val SAMPLE_SIZE = 8 * 1024
    private const val RECYCLE_BIN_DIR = ".MaterialFilesRecycleBin"

    suspend fun analyze(
        rootDir: File,
        onProgress: (ScanProgress) -> Unit
    ): StorageAnalysisResult {
        val rootCanonical = rootDir.canonicalPath
        val dirSizeMap = HashMap<String, Long>()
        val dirCountMap = HashMap<String, Int>()
        val directChildren = HashMap<String, MutableList<String>>()
        val fileSizeByPath = HashMap<String, Long>()
        val largeCandidates = ArrayList<LargeFileEntry>()
        val sizeBuckets = HashMap<Long, MutableList<LargeFileEntry>>()

        var scannedFiles = 0
        var scannedBytes = 0L
        var lastEmit = 0L

        suspend fun walk(dir: File, depth: Int): Pair<Long, Int> {
            currentCoroutineContext().ensureActive()
            if (depth > 32) {
                return 0L to 0
            }
            val dirPath = dir.absolutePath
            val children = dir.listFiles() ?: return 0L to 0
            var totalSize = 0L
            var totalCount = 0
            val childList = directChildren.getOrPut(dirPath) { ArrayList(children.size) }

            for (child in children) {
                if (child.name == RECYCLE_BIN_DIR) {
                    continue
                }
                // Skip symlinks to prevent directory cycles or double-counting.
                val isSymlink = try {
                    child.canonicalPath != File(dir.canonicalPath, child.name).path
                } catch (_: Exception) {
                    false
                }
                if (isSymlink) {
                    continue
                }
                val childPath = child.absolutePath
                if (child.isDirectory) {
                    val (subSize, subCount) = walk(child, depth + 1)
                    dirSizeMap[childPath] = subSize
                    dirCountMap[childPath] = subCount
                    totalSize += subSize
                    totalCount += subCount
                    childList.add(childPath)
                } else if (child.isFile) {
                    val size = child.length()
                    fileSizeByPath[childPath] = size
                    totalSize += size
                    totalCount++
                    scannedFiles++
                    scannedBytes += size
                    childList.add(childPath)

                    val entry = LargeFileEntry(
                        path = childPath,
                        name = child.name,
                        size = size,
                        lastModified = child.lastModified()
                    )
                    if (size >= LARGE_CANDIDATE_FLOOR) {
                        largeCandidates.add(entry)
                    }
                    if (size >= MIN_DUPLICATE_SIZE) {
                        sizeBuckets.getOrPut(size) { ArrayList(2) }.add(entry)
                    }

                    val now = System.currentTimeMillis()
                    if (scannedFiles % 200 == 0 || now - lastEmit > 250L) {
                        lastEmit = now
                        onProgress(ScanProgress(scannedFiles, scannedBytes, ScanStage.WALKING))
                    }
                }
            }
            dirSizeMap[dirPath] = totalSize
            dirCountMap[dirPath] = totalCount
            return totalSize to totalCount
        }

        walk(rootDir, 0)
        onProgress(ScanProgress(scannedFiles, scannedBytes, ScanStage.HASHING_DUPLICATES))

        val childrenByParent = HashMap<String, List<DirectoryEntry>>(directChildren.size)
        for ((parent, children) in directChildren) {
            val entries = children.map { childPath ->
                val isDir = dirSizeMap.containsKey(childPath)
                DirectoryEntry(
                    path = childPath,
                    name = File(childPath).name,
                    isDirectory = isDir,
                    size = if (isDir) dirSizeMap[childPath] ?: 0L else fileSizeByPath[childPath] ?: 0L,
                    fileCount = if (isDir) dirCountMap[childPath] ?: 0 else 1
                )
            }.sortedByDescending { it.size }
            childrenByParent[parent] = entries
        }

        // Stage 2 & 3 duplicate detection: head+tail fingerprint -> full SHA-256
        val duplicateGroups = ArrayList<DuplicateGroup>()
        val potentialBuckets = sizeBuckets.values.filter { it.size >= 2 }
            .sortedByDescending { it[0].size * (it.size - 1) }

        for (bucket in potentialBuckets) {
            currentCoroutineContext().ensureActive()
            val bySample = HashMap<String, MutableList<LargeFileEntry>>()
            for (entry in bucket) {
                val sample = computeHeadTailDigest(File(entry.path), entry.size) ?: continue
                bySample.getOrPut(sample) { ArrayList(2) }.add(entry)
            }
            for (sampleGroup in bySample.values) {
                if (sampleGroup.size < 2) {
                    continue
                }
                val byFullHash = HashMap<String, MutableList<LargeFileEntry>>()
                for (entry in sampleGroup) {
                    currentCoroutineContext().ensureActive()
                    val fullHash = computeSha256(File(entry.path)) ?: continue
                    byFullHash.getOrPut(fullHash) { ArrayList(2) }.add(entry)
                }
                for ((hash, exactGroup) in byFullHash) {
                    if (exactGroup.size >= 2) {
                        duplicateGroups.add(
                            DuplicateGroup(
                                sha256 = hash,
                                fileSize = exactGroup[0].size,
                                files = exactGroup.sortedBy { it.lastModified }
                            )
                        )
                    }
                }
            }
        }
        duplicateGroups.sortByDescending { it.reclaimableBytes }

        onProgress(ScanProgress(scannedFiles, scannedBytes, ScanStage.DONE))
        return StorageAnalysisResult(
            rootPath = rootDir.absolutePath.ifEmpty { rootCanonical },
            totalScannedBytes = scannedBytes,
            totalScannedFiles = scannedFiles,
            childrenByParent = childrenByParent,
            allLargeCandidateFiles = largeCandidates.sortedByDescending { it.size },
            duplicateGroups = duplicateGroups
        )
    }

    private fun computeHeadTailDigest(file: File, size: Long): String? =
        try {
            val md = MessageDigest.getInstance("SHA-256")
            RandomAccessFile(file, "r").use { raf ->
                val buf = ByteArray(SAMPLE_SIZE)
                val headRead = raf.read(buf, 0, minOf(size, SAMPLE_SIZE.toLong()).toInt())
                if (headRead > 0) {
                    md.update(buf, 0, headRead)
                }
                if (size > SAMPLE_SIZE * 2L) {
                    raf.seek(size - SAMPLE_SIZE)
                    val tailRead = raf.read(buf, 0, SAMPLE_SIZE)
                    if (tailRead > 0) {
                        md.update(buf, 0, tailRead)
                    }
                }
            }
            md.digest().toHexString()
        } catch (_: Exception) {
            null
        }

    private fun computeSha256(file: File): String? =
        try {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            FileInputStream(file).use { fis ->
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            md.digest().toHexString()
        } catch (_: Exception) {
            null
        }

    private fun ByteArray.toHexString(): String {
        val hex = "0123456789abcdef"
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(hex[v ushr 4]).append(hex[v and 0x0F])
        }
        return sb.toString()
    }
}
