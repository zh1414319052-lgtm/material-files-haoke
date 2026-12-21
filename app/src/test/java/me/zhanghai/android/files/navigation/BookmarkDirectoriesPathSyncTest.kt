/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import java8.nio.file.Paths
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.provider.linux.LinuxFileSystemProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class BookmarkDirectoriesPathSyncTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun installDefaultProvider() {
            try {
                FileSystemProvider.installDefaultProvider(LinuxFileSystemProvider)
            } catch (_: Throwable) {
                // Already installed
            }
        }
    }
    @Test
    fun remapExactAndDescendantPathsAfterRenameOrMove() {
        val oldDir = Paths.get("/storage/emulated/0/Invoices")
        val renamedDir = Paths.get("/storage/emulated/0/Invoices2026")
        val movedDir = Paths.get("/storage/emulated/0/Archive/Invoices")
        val nestedBookmark = Paths.get("/storage/emulated/0/Invoices/2026/Q1")
        val siblingLookalike = Paths.get("/storage/emulated/0/InvoicesBackup")

        assertEquals(
            renamedDir,
            BookmarkDirectories.remapPathAfterMoveOrRename(oldDir, oldDir, renamedDir)
        )
        assertEquals(
            Paths.get("/storage/emulated/0/Invoices2026/2026/Q1"),
            BookmarkDirectories.remapPathAfterMoveOrRename(nestedBookmark, oldDir, renamedDir)
        )
        assertEquals(
            Paths.get("/storage/emulated/0/Archive/Invoices/2026/Q1"),
            BookmarkDirectories.remapPathAfterMoveOrRename(nestedBookmark, oldDir, movedDir)
        )
        assertNull(
            BookmarkDirectories.remapPathAfterMoveOrRename(siblingLookalike, oldDir, renamedDir)
        )
    }

    @Test
    fun deleteAffectsExactAndDescendantBookmarksOnly() {
        val deletedDir = Paths.get("/storage/emulated/0/Trips")
        val nestedBookmark = Paths.get("/storage/emulated/0/Trips/Photos")
        val unrelatedLookalike = Paths.get("/storage/emulated/0/Trips2")

        assertTrue(BookmarkDirectories.isPathAffectedByDeletion(deletedDir, deletedDir))
        assertTrue(BookmarkDirectories.isPathAffectedByDeletion(nestedBookmark, deletedDir))
        assertFalse(BookmarkDirectories.isPathAffectedByDeletion(unrelatedLookalike, deletedDir))
    }
}
