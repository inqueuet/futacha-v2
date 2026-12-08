package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.exportAllFutachaHistoryArchiveThenClear
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * External review 12-07: a thread saved both by auto-save and by an archive import has two copies. The export copies
 * only the better one, but 「書き出して消去」 deletes every copy, so the copy left out was lost. The export now counts
 * such threads and the clear keeps the history (and so both copies).
 */
class HistoryArchiveOtherSavedCopyTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun aThreadSavedInTwoPlacesIsCounted() = runBlocking {
        val fs = InMemoryFileSystem()
        val autoSaved = seed(fs, "autosaved_threads", withImage = true)
        val imported = seed(fs, "imported_threads", withImage = false)

        val result = exportHistoryArchive(fs, listOf(autoSaved, imported), HistoryArchiveExportRequest(
            archiveId = "two-copies", historyEntries = listOf(historyEntry()), exportedAtEpochMillis = 1L
        )).getOrThrow()

        assertEquals(1, result.otherSavedCopyCount)
        assertEquals(0, result.failedCopyCount)
    }

    @Test fun aThreadSavedInOnePlaceIsNotCounted() = runBlocking {
        val fs = InMemoryFileSystem()
        val autoSaved = seed(fs, "autosaved_threads", withImage = true)
        val imported = SavedThreadRepository(fs, baseDirectory = "imported_threads")

        val result = exportHistoryArchive(fs, listOf(autoSaved, imported), HistoryArchiveExportRequest(
            archiveId = "one-copy", historyEntries = listOf(historyEntry()), exportedAtEpochMillis = 1L
        )).getOrThrow()

        assertEquals(0, result.otherSavedCopyCount)
    }

    @Test fun exportThenClearKeepsTheHistoryAndBothCopies() = runBlocking {
        val fs = InMemoryFileSystem()
        val autoSaved = seed(fs, "autosaved_threads", withImage = true)
        val imported = seed(fs, "imported_threads", withImage = false)
        val store = AppStateStore(FakePlatformStateStorage())
        store.setHistory(listOf(historyEntry()))
        var cleared = false

        val message = exportAllFutachaHistoryArchiveThenClear(store, fs, listOf(autoSaved, imported), "1.0") {
            cleared = true
            true
        }

        assertFalse(cleared, "the clear would delete the copy that is not in the archive")
        assertTrue(message.endsWith("1件のスレは別の場所にも保存されていて、そちらはアーカイブに入っていないため、履歴は削除していません"), message)
        assertEquals(1, store.history.first().size)
        assertTrue(fs.exists("imported_threads/img__123_payload/metadata.json"))
    }

    private suspend fun seed(fs: InMemoryFileSystem, base: String, withImage: Boolean): SavedThreadRepository {
        val repository = SavedThreadRepository(fs, baseDirectory = base)
        val storageId = "img__123_payload"
        val savedThread = SavedThread(
            threadId = "123", boardId = "img", boardName = "虹裏 img", title = "thread", storageId = storageId,
            thumbnailPath = null, savedAt = 10_000L, postCount = 1, imageCount = if (withImage) 1 else 0, videoCount = 0,
            totalSize = 3L, status = SaveStatus.COMPLETED
        )
        repository.saveIndex(SavedThreadIndex(threads = listOf(savedThread), totalSize = 3L, lastUpdated = 1L)).getOrThrow()
        val metadata = SavedThreadMetadata(
            threadId = "123", boardId = "img", boardName = "虹裏 img", boardUrl = "https://may.2chan.net/b/",
            title = "thread", storageId = storageId, savedAt = 10_000L, expiresAtLabel = null,
            posts = listOf(SavedPost(
                id = "123", order = 1, author = null, subject = null, timestamp = "now", messageHtml = "body $base",
                originalImageUrl = if (withImage) "https://example.com/src/1.jpg" else null,
                localImagePath = if (withImage) "src/1.jpg" else null,
                originalVideoUrl = null, localVideoPath = null, originalThumbnailUrl = null, localThumbnailPath = null
            )),
            totalSize = 3L, rawHtmlPath = "123.htm"
        )
        fs.writeString("$base/$storageId/metadata.json", json.encodeToString(metadata)).getOrThrow()
        fs.writeString("$base/$storageId/123.htm", "<html>$base</html>").getOrThrow()
        if (withImage) fs.writeBytes("$base/$storageId/src/1.jpg", byteArrayOf(1, 2, 3)).getOrThrow()
        return repository
    }

    private fun historyEntry() = ThreadHistoryEntry(
        threadId = "123", boardId = "img", title = "thread", titleImageUrl = "", boardName = "虹裏 img",
        boardUrl = "https://may.2chan.net/b/res/123.htm", lastVisitedEpochMillis = 10_000L, replyCount = 1
    )
}
