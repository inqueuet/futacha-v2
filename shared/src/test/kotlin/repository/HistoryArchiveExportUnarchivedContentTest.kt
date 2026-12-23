package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.HistoryArchivePayloadStatus
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.buildThreadStorageId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ADD-07: 「書き出して消去」 clears only when everything saved is in the archive. A saved thread whose metadata.json
 * cannot be read is archived as its history row only; its body and images are not in the archive, so the export
 * reports them as not copied and the clear keeps them.
 */
class HistoryArchiveExportUnarchivedContentTest {
    @Test fun anIndexedThreadWithUnreadableMetadataCountsAsNotCopied() = runBlocking {
        val fs = InMemoryFileSystem()
        val repository = SavedThreadRepository(fs, baseDirectory = "autosaved_threads")
        val storageId = "img__123_payload"
        repository.saveIndex(SavedThreadIndex(threads = listOf(savedThread(storageId)), totalSize = 3L, lastUpdated = 1L)).getOrThrow()
        fs.writeString("autosaved_threads/$storageId/metadata.json", "{ not json").getOrThrow()
        fs.writeBytes("autosaved_threads/$storageId/src/1.jpg", byteArrayOf(1, 2, 3)).getOrThrow()

        val result = export(fs, repository, listOf(historyEntry("123")))

        assertEquals(HistoryArchivePayloadStatus.HISTORY_ONLY, result.manifest.entries.single().payloadStatus)
        assertTrue(result.failedCopyCount > 0, "the saved body and images are not in the archive")
    }

    @Test fun anUnindexedThreadWithUnreadableMetadataCountsAsNotCopied() = runBlocking {
        val fs = InMemoryFileSystem()
        val repository = SavedThreadRepository(fs, baseDirectory = "autosaved_threads")
        val storageId = buildThreadStorageId("img", "123")
        fs.writeString("autosaved_threads/$storageId/metadata.json", "{ not json").getOrThrow()
        fs.writeBytes("autosaved_threads/$storageId/src/1.jpg", byteArrayOf(1, 2, 3)).getOrThrow()

        val result = export(fs, repository, listOf(historyEntry("123")))

        assertTrue(result.failedCopyCount > 0, "the saved body and images are not in the archive")
    }

    /** The record is damaged and its backup reads (so the thread still opens): the archive holds the one that reads. */
    @Test fun aDamagedRecordIsArchivedAsItsBackup() = runBlocking {
        val fs = InMemoryFileSystem()
        val repository = SavedThreadRepository(fs, baseDirectory = "autosaved_threads")
        val storageId = "img__123_payload"
        repository.saveIndex(SavedThreadIndex(threads = listOf(savedThread(storageId)), totalSize = 3L, lastUpdated = 1L)).getOrThrow()
        val good = """{"threadId":"123","boardId":"img","boardName":"img","boardUrl":"https://may.2chan.net/img/","title":"t","storageId":"$storageId","savedAt":1,"expiresAtLabel":null,"posts":[],"totalSize":3}"""
        for (damaged in listOf("{ not json", null)) {
            if (damaged == null) fs.delete("autosaved_threads/$storageId/metadata.json").getOrThrow()
            else fs.writeString("autosaved_threads/$storageId/metadata.json", damaged).getOrThrow()
            fs.writeString("autosaved_threads/$storageId/metadata.json.backup", good).getOrThrow()

            val plan = repository.planHistoryArchivePayload(historyEntry("123"), "archive", "snapshot").getOrThrow()

            val record = plan.sourceFiles.single { it.archiveRelativePath.endsWith("/metadata.json") }
            assertEquals("$storageId/metadata.json.backup", record.sourceRelativePath)
            assertEquals(0, plan.unreadableSavedThreadCount)
        }
    }

    @Test fun aHistoryEntryWithNothingSavedIsNotAFailure() = runBlocking {
        val fs = InMemoryFileSystem()
        val repository = SavedThreadRepository(fs, baseDirectory = "autosaved_threads")

        val result = export(fs, repository, listOf(historyEntry("456")))

        assertEquals(HistoryArchivePayloadStatus.HISTORY_ONLY, result.manifest.entries.single().payloadStatus)
        assertEquals(0, result.failedCopyCount)
    }

    // C-6: plain 全件/選択 export said 「作成しました」 even when saved files were left out. futacha says how many; the
    // compat and futaber callers (no flag) keep their text.
    @Test fun futachasExportSaysHowManySavedFilesWereNotWritten() = runBlocking {
        // Each export gets its own file system: two exports in the same millisecond share an archive id.
        suspend fun brokenSave(): Pair<InMemoryFileSystem, SavedThreadRepository> {
            val fs = InMemoryFileSystem()
            val repository = SavedThreadRepository(fs, baseDirectory = "autosaved_threads")
            val storageId = "img__123_payload"
            repository.saveIndex(SavedThreadIndex(threads = listOf(savedThread(storageId)), totalSize = 3L, lastUpdated = 1L)).getOrThrow()
            fs.writeString("autosaved_threads/$storageId/metadata.json", "{ not json").getOrThrow()
            return fs to repository
        }
        val store = com.valoser.futacha.shared.state.AppStateStore(com.valoser.futacha.shared.state.FakePlatformStateStorage())
        val entries = listOf(historyEntry("123"))

        val (fs, repository) = brokenSave()
        val futacha = com.valoser.futacha.shared.ui.exportSelectedFutachaHistoryArchive(
            store, fs, com.valoser.futacha.shared.ui.HistoryArchiveSources.of(repository, null, null), "1.0", entries, reportFailedCopies = true
        )
        assertTrue(Regex("保存済みのファイル\\d+件を書き出せませんでした").containsMatchIn(futacha), futacha)
        val (otherFs, otherRepository) = brokenSave()
        val others = com.valoser.futacha.shared.ui.exportSelectedFutachaHistoryArchive(store, otherFs, com.valoser.futacha.shared.ui.HistoryArchiveSources.of(otherRepository, null, null), "1.0", entries)
        assertTrue(others.startsWith("履歴アーカイブを作成しました: 1件 ("), others)
        assertTrue("書き出せません" !in others, others)
        assertEquals(
            "履歴アーカイブを作成しました: 2件 (d)",
            com.valoser.futacha.shared.ui.buildFutachaHistoryArchiveExportMessage(2, "d", failedCopyCount = 0)
        )
    }

    private suspend fun export(fs: InMemoryFileSystem, repository: SavedThreadRepository, entries: List<ThreadHistoryEntry>) =
        exportHistoryArchive(fs, listOf(repository), HistoryArchiveExportRequest(
            archiveId = "archive-test", historyEntries = entries, exportedAtEpochMillis = 1L
        )).getOrThrow()

    private fun savedThread(storageId: String) = SavedThread(
        threadId = "123", boardId = "img", boardName = "虹裏 img", title = "thread", storageId = storageId,
        thumbnailPath = null, savedAt = 10_000L, postCount = 1, imageCount = 1, videoCount = 0, totalSize = 3L,
        status = SaveStatus.COMPLETED
    )

    private fun historyEntry(threadId: String, boardId: String = "img", visitedAt: Long = 10_000L) = ThreadHistoryEntry(
        threadId = threadId, boardId = boardId, title = "thread $threadId", titleImageUrl = "", boardName = "虹裏 img",
        boardUrl = "https://may.2chan.net/b/res/$threadId.htm", lastVisitedEpochMillis = visitedAt, replyCount = 1
    )
}
