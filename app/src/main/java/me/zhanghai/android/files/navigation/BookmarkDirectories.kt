/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import android.os.Looper
import java8.nio.file.Path
import me.zhanghai.android.files.app.mainExecutor
import me.zhanghai.android.files.provider.common.resolveForeign
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.removeFirst
import me.zhanghai.android.files.util.valueCompat

object BookmarkDirectories {
    fun add(bookmarkDirectory: BookmarkDirectory) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat.toMutableList()
            .apply { add(bookmarkDirectory) }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }

    fun move(fromPosition: Int, toPosition: Int) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat.toMutableList()
            .apply { add(toPosition, removeAt(fromPosition)) }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }

    fun replace(bookmarkDirectory: BookmarkDirectory) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat.toMutableList()
            .apply { this[indexOfFirst { it.id == bookmarkDirectory.id }] = bookmarkDirectory }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }

    fun remove(bookmarkDirectory: BookmarkDirectory) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat.toMutableList()
            .apply { removeFirst { it.id == bookmarkDirectory.id } }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }

    fun onPathMovedOrRenamed(sourcePath: Path, targetPath: Path) {
        if (sourcePath == targetPath) {
            return
        }
        runOnMainThread {
            val current = Settings.BOOKMARK_DIRECTORIES.valueCompat
            var changed = false
            val updated = current.map { bookmark ->
                val remapped = remapPathAfterMoveOrRename(bookmark.path, sourcePath, targetPath)
                if (remapped != null && remapped != bookmark.path) {
                    changed = true
                    bookmark.copy(path = remapped)
                } else {
                    bookmark
                }
            }
            if (changed) {
                Settings.BOOKMARK_DIRECTORIES.putValue(updated)
            }
        }
    }

    fun onPathDeleted(deletedPath: Path) {
        runOnMainThread {
            val current = Settings.BOOKMARK_DIRECTORIES.valueCompat
            val updated = current.filterNot { isPathAffectedByDeletion(it.path, deletedPath) }
            if (updated.size != current.size) {
                Settings.BOOKMARK_DIRECTORIES.putValue(updated)
            }
        }
    }

    internal fun remapPathAfterMoveOrRename(
        bookmarkPath: Path,
        sourcePath: Path,
        targetPath: Path
    ): Path? {
        if (bookmarkPath.fileSystem != sourcePath.fileSystem) {
            return null
        }
        if (bookmarkPath == sourcePath) {
            return targetPath
        }
        if (!bookmarkPath.startsWith(sourcePath)) {
            return null
        }
        val relative = sourcePath.relativize(bookmarkPath)
        return if (sourcePath.fileSystem == targetPath.fileSystem) {
            targetPath.resolve(relative)
        } else {
            targetPath.resolveForeign(relative)
        }
    }

    internal fun isPathAffectedByDeletion(bookmarkPath: Path, deletedPath: Path): Boolean =
        bookmarkPath.fileSystem == deletedPath.fileSystem && bookmarkPath.startsWith(deletedPath)

    private fun runOnMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainExecutor.execute(action)
        }
    }
}
