package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Audit 2026-12-08 G05: a partial import looked for a complete copy of the thread before taking the index lock. A
 * second import of the same archive running at once could index the complete copy after that look, and the partial
 * add then took it out of the index. The look is now made again under the lock.
 */
class HistoryArchiveKeepCompleteRaceTest {
    private val json = Json { ignoreUnknownKeys = true }

    /** Runs [beforeMetadata] once, when the import writes a revision's metadata.json (after its early look). */
    private class HookedFileSystem(
        private val inner: InMemoryFileSystem,
        var beforeMetadata: (suspend (String) -> Unit)?,
    ) : FileSystem by inner {
        override suspend fun writeString(path: String, content: String): Result<Unit> {
            val hook = beforeMetadata
            if (hook != null && path.startsWith("$IMPORTED_HISTORY_DIRECTORY/") && path.endsWith("/metadata.json") &&
                "__revision_" in path
            ) {
                beforeMetadata = null
                hook(path)
            }
            return inner.writeString(path, content)
        }
    }

    @Test fun aCompleteCopyIndexedDuringAPartialImportIsKept() = runBlocking {
        val memory = InMemoryFileSystem()
        val archive = exportOne(memory)
        deleteArchivedImage(memory, archive)
        val fs = HookedFileSystem(memory, null)
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        var completeId = ""
        fs.beforeMetadata = { path ->
            // The other import finishes its complete copy of the same thread now.
            val logical = path.removePrefix("$IMPORTED_HISTORY_DIRECTORY/").substringBefore("__revision_")
            completeId = logical + "__revision_" + "0123456789abcdef0123456789abcdef"
            memory.writeString("$IMPORTED_HISTORY_DIRECTORY/$completeId/metadata.json", "{}").getOrThrow()
            imported.addThreadSnapshotToIndex(
                SavedThread(
                    threadId = "123", boardId = "img", boardName = "虹裏 img", title = "thread", storageId = completeId,
                    thumbnailPath = null, savedAt = 10_000L, postCount = 1, imageCount = 1, videoCount = 0,
                    totalSize = 3L, status = SaveStatus.COMPLETED
                ),
                mutationStartedAtMillis = Long.MAX_VALUE,
                replacesArchiveStorageId = logical
            ).getOrThrow()
        }

        val result = importHistoryArchive(fs, imported, HistoryArchiveImportRequest(archive)).getOrThrow()

        val kept = imported.getAllThreads().single()
        assertEquals(completeId, kept.storageId, "the partial copy replaced the complete one")
        assertEquals(SaveStatus.COMPLETED, kept.status)
        assertEquals(1, result.keptCompleteCount)
        assertTrue(result.importedHistoryEntries.single().hasAutoSave)
        val folders = memory.listFiles(IMPORTED_HISTORY_DIRECTORY).map { it.trim('/').substringAfterLast('/') }
            .filter { it.startsWith("archive_") }
        assertEquals(listOf(completeId), folders, "the partial copy's folder is not left behind")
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
