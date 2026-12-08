package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ADD-06: entries with long board IDs keep distinct snapshot IDs (the end that tells them apart is not cut off). */
class HistoryArchiveSnapshotIdTest {
    @Test fun longBoardIdsKeepDistinctSnapshotIds() = runBlocking {
        val fs = InMemoryFileSystem()
        val repository = SavedThreadRepository(fs, baseDirectory = "autosaved_threads")
        val board = "b".repeat(90)
        val thread = "1234567890123456"
        val entries = listOf(
            historyEntry(thread, board, visitedAt = 1_779_753_600_001L),
            historyEntry(thread, board, visitedAt = 1_779_753_600_002L)
        )

        val result = exportHistoryArchive(fs, listOf(repository), HistoryArchiveExportRequest(
            archiveId = "archive-test", historyEntries = entries, exportedAtEpochMillis = 1L
        )).getOrThrow()

        val ids = result.manifest.entries.map { it.snapshotId }
        assertEquals(entries.size, ids.toSet().size, "snapshot IDs collide: $ids")
        assertTrue(ids.all { it.length <= 120 }, "$ids")
    }

    // P12-06: the import side cut the same IDs at 80 and refused the archive as "duplicate storage locations".
    @Test fun longSnapshotIdsKeepDistinctStorageIdsOnImport() = runBlocking {
        val fs = InMemoryFileSystem()
        val repository = SavedThreadRepository(fs, baseDirectory = "autosaved_threads")
        val board = "b".repeat(90)
        val entries = listOf(
            historyEntry("1234567890123456", board, visitedAt = 1_779_753_600_001L),
            historyEntry("1234567890123456", board, visitedAt = 1_779_753_600_002L),
            historyEntry("1234567890123457", board, visitedAt = 1_779_753_600_001L),
        )
        val manifest = exportHistoryArchive(fs, listOf(repository), HistoryArchiveExportRequest(
            archiveId = "archive-" + "x".repeat(100), historyEntries = entries, exportedAtEpochMillis = 1L
        )).getOrThrow().manifest

        val storageIds = manifest.entries.map { buildImportedHistoryStorageId(manifest.archiveId, it.snapshotId) }
        assertEquals(entries.size, storageIds.toSet().size, "storage IDs collide: $storageIds")
        assertTrue(storageIds.all { it.length <= 180 }, "$storageIds")
        // Short IDs are unchanged.
        assertEquals("archive_a__img_1_v2", buildImportedHistoryStorageId("a", "img_1_v2"))
    }

    private fun historyEntry(threadId: String, boardId: String, visitedAt: Long) = ThreadHistoryEntry(
        threadId = threadId, boardId = boardId, title = "thread $threadId", titleImageUrl = "", boardName = "board",
        boardUrl = "https://may.2chan.net/b/res/$threadId.htm", lastVisitedEpochMillis = visitedAt, replyCount = 1
    )
}
