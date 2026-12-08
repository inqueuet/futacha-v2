package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.importLatestFutachaHistoryArchive
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Audit 2026-12-08 G07: a thread whose saved data the archive declared but held damaged (its metadata cut short) was
 * counted as history-only, like a thread that never had saved data, and the import said nothing about it.
 */
class HistoryArchiveDamagedPayloadTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun aDamagedSavedThreadIsCountedAsDamagedNotHistoryOnly() = runBlocking {
        val fs = InMemoryFileSystem()
        val archive = exportOne(fs)
        damageMetadata(fs, archive)
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)

        val result = importHistoryArchive(fs, imported, HistoryArchiveImportRequest(archive)).getOrThrow()

        assertEquals(1, result.damagedPayloadCount)
        assertEquals(0, result.historyOnlyCount)
        assertEquals(1, result.importedHistoryEntries.size, "the history still goes in")
        assertTrue(imported.getAllThreads().isEmpty())
    }

    @Test fun theImportMessageSaysSo() = runBlocking {
        val fs = InMemoryFileSystem()
        val archive = exportOne(fs)
        damageMetadata(fs, archive)
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        val message = importLatestFutachaHistoryArchive(AppStateStore(FakePlatformStateStorage()), fs, imported)

        assertTrue(message.endsWith("。保存データが壊れているか書き込めなかった1件は、履歴だけ読み込みました"), message)
    }

    @Test fun anIntactArchiveKeepsTodaysMessage() = runBlocking {
        val fs = InMemoryFileSystem()
        exportOne(fs)
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        val message = importLatestFutachaHistoryArchive(AppStateStore(FakePlatformStateStorage()), fs, imported)

        assertTrue("壊れている" !in message, message)
    }

    private suspend fun damageMetadata(fs: InMemoryFileSystem, archive: String) {
        val manifest = fs.readString("$archive/manifest.json").getOrThrow()
        val path = Regex("\"metadataPath\":\\s*\"([^\"]+)\"").find(manifest)!!.groupValues[1]
        fs.writeString("$archive/$path", "{\"cut").getOrThrow()
    }

    private suspend fun exportOne(fs: InMemoryFileSystem): String {
        val source = SavedThreadRepository(fs, baseDirectory = "autosaved_threads")
        val storageId = "img__123_payload"
        source.saveIndex(SavedThreadIndex(threads = listOf(SavedThread(
            threadId = "123", boardId = "img", boardName = "虹裏 img", title = "thread", storageId = storageId,
            thumbnailPath = null, savedAt = 10_000L, postCount = 1, imageCount = 1, videoCount = 0, totalSize = 3L,
            status = SaveStatus.COMPLETED
        )), totalSize = 3L, lastUpdated = 1L)).getOrThrow()
        val metadata = SavedThreadMetadata(
            threadId = "123", boardId = "img", boardName = "虹裏 img", boardUrl = "https://may.2chan.net/b/",
            title = "thread", storageId = storageId, savedAt = 10_000L, expiresAtLabel = null,
            posts = listOf(SavedPost(
                id = "123", order = 1, author = null, subject = null, timestamp = "now", messageHtml = "body",
                originalImageUrl = "https://example.com/src/1.jpg", localImagePath = "src/1.jpg",
                originalVideoUrl = null, localVideoPath = null, originalThumbnailUrl = null, localThumbnailPath = null
            )),
            totalSize = 3L, rawHtmlPath = "123.htm"
        )
        fs.writeString("autosaved_threads/$storageId/metadata.json", json.encodeToString(metadata)).getOrThrow()
        fs.writeString("autosaved_threads/$storageId/123.htm", "<html>thread</html>").getOrThrow()
        fs.writeBytes("autosaved_threads/$storageId/src/1.jpg", byteArrayOf(1, 2, 3)).getOrThrow()
        return exportHistoryArchive(fs, listOf(source), HistoryArchiveExportRequest(
            archiveId = "history_1779753600000", historyEntries = listOf(historyEntry()), exportedAtEpochMillis = 1_779_753_600_000L
        )).getOrThrow().archiveDirectory
    }

    private fun historyEntry() = ThreadHistoryEntry(
        threadId = "123", boardId = "img", title = "thread", titleImageUrl = "", boardName = "虹裏 img",
        boardUrl = "https://may.2chan.net/b/res/123.htm", lastVisitedEpochMillis = 10_000L, replyCount = 1
    )
}
