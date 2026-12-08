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
 * External review 12-07: importing an archive again after one of its files went missing replaced the complete copy
 * the first import had saved with a copy missing that file. The complete copy is now kept and the import says so.
 */
class HistoryArchiveKeepCompleteOnReimportTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun aPartialReimportKeepsTheCompleteCopy() = runBlocking {
        val fs = InMemoryFileSystem()
        val archive = exportOne(fs)
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        importHistoryArchive(fs, imported, HistoryArchiveImportRequest(archive)).getOrThrow()
        val complete = imported.getAllThreads().single()
        assertEquals(SaveStatus.COMPLETED, complete.status)

        deleteArchivedImage(fs, archive)
        val again = importHistoryArchive(fs, imported, HistoryArchiveImportRequest(archive)).getOrThrow()

        assertEquals(1, again.keptCompleteCount)
        assertEquals(0, again.partialPayloadCount)
        assertTrue(again.importedHistoryEntries.single().hasAutoSave, "the thread is still saved here")
        val kept = imported.getAllThreads().single()
        assertEquals(complete.storageId, kept.storageId)
        assertEquals(SaveStatus.COMPLETED, kept.status)
        assertEquals(listOf<Byte>(1, 2, 3), fs.readBytes("$IMPORTED_HISTORY_DIRECTORY/${kept.storageId}/src/1.jpg").getOrThrow().toList())
        // The copy made for the partial import is not left behind.
        val folders = fs.listFiles(IMPORTED_HISTORY_DIRECTORY).map { it.trim('/').substringAfterLast('/') }.filter { it.startsWith("archive_") }
        assertEquals(listOf(kept.storageId), folders, "only the complete copy's folder")
    }

    @Test fun aPartialFirstImportIsStillImported() = runBlocking {
        val fs = InMemoryFileSystem()
        val archive = exportOne(fs)
        deleteArchivedImage(fs, archive)
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)

        val result = importHistoryArchive(fs, imported, HistoryArchiveImportRequest(archive)).getOrThrow()

        assertEquals(0, result.keptCompleteCount)
        assertEquals(1, result.partialPayloadCount)
        assertEquals(SaveStatus.PARTIAL, imported.getAllThreads().single().status)
    }

    @Test fun theImportMessageSaysTheCompleteCopyWasKept() = runBlocking {
        val fs = InMemoryFileSystem()
        val archive = exportOne(fs)
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        val store = AppStateStore(FakePlatformStateStorage())
        val first = importLatestFutachaHistoryArchive(store, fs, imported)
        assertTrue("欠けている" !in first, first)

        deleteArchivedImage(fs, archive)
        val second = importLatestFutachaHistoryArchive(store, fs, imported)

        assertTrue(second.endsWith("。画像などが欠けている1件は、すでに保存されている完全な方をそのまま残しました"), second)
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

    private suspend fun deleteArchivedImage(fs: InMemoryFileSystem, archive: String) {
        val manifest = fs.readString("$archive/manifest.json").getOrThrow()
        val path = Regex("\"relativePath\":\"([^\"]+/src/1\\.jpg)\"").find(manifest)!!.groupValues[1]
        fs.delete("$archive/$path").getOrThrow()
    }

    private fun historyEntry() = ThreadHistoryEntry(
        threadId = "123", boardId = "img", title = "thread", titleImageUrl = "", boardName = "虹裏 img",
        boardUrl = "https://may.2chan.net/b/res/123.htm", lastVisitedEpochMillis = 10_000L, replyCount = 1
    )
}
