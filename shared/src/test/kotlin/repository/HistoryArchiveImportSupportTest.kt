package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.HistoryArchivePayloadStatus
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.importAppHistoryArchive
import com.valoser.futacha.shared.state.resolveHistoryArchiveImportMergeEntries
import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HistoryArchiveImportSupportTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun importHistoryArchive_restoresPayloadIntoImportedRepository() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val sourceRepository = seedSavedThread(fileSystem, threadId = "123")
        val export = exportHistoryArchive(
            fileSystem = fileSystem,
            sourceRepositories = listOf(sourceRepository),
            request = HistoryArchiveExportRequest(
                archiveId = "archive-0526",
                historyEntries = listOf(historyEntry("123", visited = 10_000L)),
                exportedAtEpochMillis = 1_779_753_600_000L
            )
        ).getOrThrow()
        val importedRepository = SavedThreadRepository(fileSystem, baseDirectory = IMPORTED_HISTORY_DIRECTORY)

        val importResult = importHistoryArchive(
            fileSystem = fileSystem,
            destinationRepository = importedRepository,
            request = HistoryArchiveImportRequest(export.archiveDirectory)
        ).getOrThrow()

        assertEquals(1, importResult.restoredPayloadCount)
        assertEquals(0, importResult.historyOnlyCount)
        assertEquals(0, importResult.partialPayloadCount)
        assertTrue(importResult.importedHistoryEntries.single().hasAutoSave)
        val importedThread = importedRepository.getAllThreads().single()
        assertEquals("123", importedThread.threadId)
        assertEquals(SaveStatus.COMPLETED, importedThread.status)
        val metadata = importedRepository.loadThreadMetadata("123", "img").getOrThrow()
        assertEquals(importedThread.storageId, metadata.storageId)
        assertEquals(
            byteArrayOf(1, 2, 3).toList(),
            fileSystem.readBytes(
                "$IMPORTED_HISTORY_DIRECTORY/${importedThread.storageId}/src/1.jpg"
            ).getOrThrow().toList()
        )

        importHistoryArchive(
            fileSystem = fileSystem,
            destinationRepository = importedRepository,
            request = HistoryArchiveImportRequest(export.archiveDirectory)
        ).getOrThrow()
        val revision = importedRepository.getAllThreads().single()
        assertTrue(revision.storageId != importedThread.storageId)
        assertFalse(fileSystem.exists("$IMPORTED_HISTORY_DIRECTORY/${importedThread.storageId}/metadata.json"))
    }

    // F-8: P12-06 changed the storage ID of every snapshot ID over 80 characters (all あいもげ threads). An archive first
    // imported by a Phase 11 build (each segment cut at 80) and imported again left a second copy of each such thread.
    @Test
    fun reimportingAnArchiveAPhase11BuildImportedReplacesItsLongIdThreads() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val board = "aimoge-yuri__0f8e2d4c-3b7a-4e19-9c55-7d2a1b6e8f30"
        val sourceRepository = seedSavedThread(fileSystem, threadId = "12345678", boardId = board)
        val export = exportHistoryArchive(
            fileSystem = fileSystem,
            sourceRepositories = listOf(sourceRepository),
            request = HistoryArchiveExportRequest(
                archiveId = "archive-0526",
                historyEntries = listOf(historyEntry("12345678", visited = 1_779_753_600_000L, boardId = board)),
                exportedAtEpochMillis = 1_779_753_600_000L
            )
        ).getOrThrow()
        val entry = export.manifest.entries.single()
        assertTrue(entry.snapshotId.length > 80, entry.snapshotId)
        val legacyLogicalId = buildLegacyImportedHistoryStorageId(export.manifest.archiveId, entry.snapshotId)
        assertTrue(legacyLogicalId != buildImportedHistoryStorageId(export.manifest.archiveId, entry.snapshotId))
        // What a Phase 11 build left: the thread under its old ID's revision.
        val importedRepository = SavedThreadRepository(fileSystem, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        importHistoryArchive(fileSystem, importedRepository, HistoryArchiveImportRequest(export.archiveDirectory)).getOrThrow()
        val first = importedRepository.getAllThreads().single()
        val oldStorageId = legacyLogicalId + "__revision_" + "0123456789abcdef".repeat(2)
        val oldMetadata = fileSystem.readString("$IMPORTED_HISTORY_DIRECTORY/${first.storageId}/metadata.json").getOrThrow()
        fileSystem.writeString("$IMPORTED_HISTORY_DIRECTORY/$oldStorageId/metadata.json", oldMetadata).getOrThrow()
        importedRepository.saveIndex(
            SavedThreadIndex(threads = listOf(first.copy(storageId = oldStorageId)), totalSize = first.totalSize, lastUpdated = 1L)
        ).getOrThrow()
        importHistoryArchive(fileSystem, importedRepository, HistoryArchiveImportRequest(export.archiveDirectory)).getOrThrow()

        val threads = importedRepository.getAllThreads()
        assertEquals(1, threads.size, threads.map { it.storageId }.toString())
        assertTrue(threads.single().storageId != oldStorageId)
        assertFalse(fileSystem.exists("$IMPORTED_HISTORY_DIRECTORY/$oldStorageId/metadata.json"))
    }

    @Test
    fun cancelledImportKeepsCompletedSnapshotsAndHistoryTogether() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val first = seedSavedThread(fileSystem, threadId = "123")
        val second = seedSavedThread(fileSystem, threadId = "456")
        val export = exportHistoryArchive(
            fileSystem,
            listOf(first, second),
            HistoryArchiveExportRequest("interrupted", listOf(historyEntry("123", 1), historyEntry("456", 2)), 10L)
        ).getOrThrow()
        val laterMetadata = export.manifest.entries.last().metadataPath
        assertTrue(laterMetadata != null)
        val interrupted = object : FileSystem by fileSystem {
            override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> {
                if (path == "${export.archiveDirectory}/$laterMetadata") throw CancellationException("test")
                return fileSystem.readByteStream(path, block)
            }
        }
        val historyStore = AppStateStore(FakePlatformStateStorage())
        val saved = SavedThreadRepository(fileSystem, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        assertFailsWith<CancellationException> {
            importAppHistoryArchive(historyStore, interrupted, saved, export.archiveDirectory)
        }
        assertEquals(listOf("123"), saved.getAllThreads().map { it.threadId })
        assertEquals(listOf("123"), historyStore.readHistory().map { it.threadId })
    }

    @Test
    fun importHistoryArchive_importsOnlySelectedSnapshots() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val sourceRepository = seedSavedThread(fileSystem, threadId = "123")
        val export = exportHistoryArchive(
            fileSystem = fileSystem,
            sourceRepositories = listOf(sourceRepository),
            request = HistoryArchiveExportRequest(
                archiveId = "archive-selected",
                historyEntries = listOf(
                    historyEntry("123", visited = 10_000L),
                    historyEntry("456", visited = 20_000L)
                ),
                exportedAtEpochMillis = 1_779_753_600_000L
            )
        ).getOrThrow()
        val selectedSnapshot = export.manifest.entries.first { it.historyEntry.threadId == "456" }.snapshotId
        val importedRepository = SavedThreadRepository(fileSystem, baseDirectory = IMPORTED_HISTORY_DIRECTORY)

        val importResult = importHistoryArchive(
            fileSystem = fileSystem,
            destinationRepository = importedRepository,
            request = HistoryArchiveImportRequest(
                archiveDirectory = export.archiveDirectory,
                selectedSnapshotIds = setOf(selectedSnapshot)
            )
        ).getOrThrow()

        assertEquals(listOf("456"), importResult.importedHistoryEntries.map { it.threadId })
        assertEquals(1, importResult.historyOnlyCount)
        assertEquals(1, importResult.skippedEntryCount)
        assertEquals(emptyList(), importedRepository.getAllThreads())
    }

    @Test
    fun importHistoryArchive_preservesOlderSnapshotsWhenOverlappingThreadIsImportedLater() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val firstSource = seedSavedThread(fileSystem, threadId = "123", storageId = "img__123_old", savedAt = 10_000L)
        val firstExport = exportHistoryArchive(
            fileSystem = fileSystem,
            sourceRepositories = listOf(firstSource),
            request = HistoryArchiveExportRequest(
                archiveId = "archive-0526",
                historyEntries = listOf(historyEntry("123", visited = 10_000L, readIndex = 1)),
                exportedAtEpochMillis = 1_779_753_600_000L
            )
        ).getOrThrow()
        val secondSource = seedSavedThread(fileSystem, threadId = "123", storageId = "img__123_new", savedAt = 20_000L)
        val secondExport = exportHistoryArchive(
            fileSystem = fileSystem,
            sourceRepositories = listOf(secondSource),
            request = HistoryArchiveExportRequest(
                archiveId = "archive-0527",
                historyEntries = listOf(historyEntry("123", visited = 20_000L, readIndex = 5)),
                exportedAtEpochMillis = 1_779_840_000_000L
            )
        ).getOrThrow()
        val importedRepository = SavedThreadRepository(fileSystem, baseDirectory = IMPORTED_HISTORY_DIRECTORY)

        val firstImport = importHistoryArchive(
            fileSystem = fileSystem,
            destinationRepository = importedRepository,
            request = HistoryArchiveImportRequest(firstExport.archiveDirectory)
        ).getOrThrow()
        val secondImport = importHistoryArchive(
            fileSystem = fileSystem,
            destinationRepository = importedRepository,
            request = HistoryArchiveImportRequest(secondExport.archiveDirectory)
        ).getOrThrow()
        val merged = resolveHistoryArchiveImportMergeEntries(
            currentHistory = firstImport.importedHistoryEntries,
            importedHistory = secondImport.importedHistoryEntries
        )

        assertEquals(2, importedRepository.getAllThreads().size)
        assertFalse(importedRepository.getAllThreads()[0].storageId == importedRepository.getAllThreads()[1].storageId)
        assertEquals(1, merged.updatedHistory.size)
        assertEquals(20_000L, merged.updatedHistory.single().lastVisitedEpochMillis)
        assertEquals(5, merged.updatedHistory.single().lastReadItemIndex)
    }

    @Test
    fun historyArchiveRelativePathsRejectEscapesAndPlatformAmbiguity() {
        assertTrue(isSafeHistoryArchiveRelativePath("threads/archive/snapshot/metadata.json"))
        assertFalse(isSafeHistoryArchiveRelativePath("../private/cookies.json"))
        assertFalse(isSafeHistoryArchiveRelativePath("threads/archive/../../private/cookies.json"))
        assertFalse(isSafeHistoryArchiveRelativePath("/absolute/metadata.json"))
        assertFalse(isSafeHistoryArchiveRelativePath("threads\\archive\\metadata.json"))
        assertFalse(isSafeHistoryArchiveRelativePath("threads//metadata.json"))
        assertFalse(isSafeHistoryArchiveRelativePath("threads/./metadata.json"))
        assertFalse(isSafeHistoryArchiveRelativePath("threads/archive/metadata.json\u0000ignored"))
    }

    @Test
    fun importedMetadataRetainsOnlySuccessfullyCopiedRelativeFiles() {
        val metadata = SavedThreadMetadata(
            threadId = "123",
            boardId = "img",
            boardName = "board",
            boardUrl = "https://example.invalid/b/",
            title = "thread",
            savedAt = 1L,
            expiresAtLabel = null,
            rawHtmlPath = "123.htm",
            posts = listOf(
                SavedPost(
                    id = "123",
                    order = 1,
                    author = null,
                    subject = null,
                    timestamp = "",
                    messageHtml = "body",
                    originalImageUrl = "https://example.invalid/src/123.jpg",
                    localImagePath = "src/123.jpg",
                    originalVideoUrl = null,
                    localVideoPath = "../private/video.webm",
                    originalThumbnailUrl = "https://example.invalid/thumb/123s.jpg",
                    localThumbnailPath = "thumb/missing.jpg",
                    extraAttachments = listOf(com.valoser.futacha.shared.model.SavedAttachment(
                        originalUrl = "https://example.invalid/src/2.jpg", localPath = "src/2.jpg",
                        localThumbnailPath = "../private/2.jpg"
                    ))
                )
            ),
            totalSize = 0L
        )

        val sanitized = sanitizeImportedMetadataLocalPaths(
            metadata = metadata,
            copiedRelativePaths = setOf("123.htm", "src/123.jpg", "src/2.jpg")
        )

        assertEquals("123.htm", sanitized.rawHtmlPath)
        assertEquals("src/123.jpg", sanitized.posts.single().localImagePath)
        assertEquals(null, sanitized.posts.single().localVideoPath)
        assertEquals(null, sanitized.posts.single().localThumbnailPath)
        assertEquals("src/2.jpg", sanitized.posts.single().extraAttachments.single().localPath)
        assertEquals(null, sanitized.posts.single().extraAttachments.single().localThumbnailPath)
    }

    // C-1: the export read only the auto-save and the active save folder, so an imported thread's body and images
    // were left out of the new archive (and 「書き出してから削除」 then purged imported_threads).
    @Test
    fun anImportedThreadsBodyAndImagesGoIntoTheNextArchive() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val sourceRepository = seedSavedThread(fileSystem, threadId = "123")
        val first = exportHistoryArchive(
            fileSystem = fileSystem,
            sourceRepositories = listOf(sourceRepository),
            request = HistoryArchiveExportRequest(
                archiveId = "archive-first", historyEntries = listOf(historyEntry("123", visited = 10_000L)),
                exportedAtEpochMillis = 1_779_753_600_000L
            )
        ).getOrThrow()
        val imported = SavedThreadRepository(fileSystem, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        val importedEntries = importHistoryArchive(fileSystem, imported, HistoryArchiveImportRequest(first.archiveDirectory))
            .getOrThrow().importedHistoryEntries
        // Only the imported copy is left (the original auto-save was cleared earlier).
        val sources = com.valoser.futacha.shared.ui.HistoryArchiveSources.of(null, null, imported).repositories
        assertEquals(listOf(imported), sources)
        val second = exportHistoryArchive(
            fileSystem = fileSystem,
            sourceRepositories = sources,
            request = HistoryArchiveExportRequest(
                archiveId = "archive-second", historyEntries = importedEntries, exportedAtEpochMillis = 1_779_753_700_000L
            )
        ).getOrThrow()
        assertEquals(HistoryArchivePayloadStatus.FULL, second.manifest.entries.single().payloadStatus)
        assertEquals(0, second.failedCopyCount)

        val restored = SavedThreadRepository(fileSystem, baseDirectory = "restored_threads")
        val result = importHistoryArchive(fileSystem, restored, HistoryArchiveImportRequest(second.archiveDirectory)).getOrThrow()
        assertEquals(1, result.restoredPayloadCount)
        val thread = restored.getAllThreads().single()
        assertEquals(
            byteArrayOf(1, 2, 3).toList(),
            fileSystem.readBytes("restored_threads/${thread.storageId}/src/1.jpg").getOrThrow().toList()
        )
    }

    private suspend fun seedSavedThread(
        fileSystem: InMemoryFileSystem,
        threadId: String,
        storageId: String = "img__${threadId}_payload",
        savedAt: Long = 10_000L,
        boardId: String = "img"
    ): SavedThreadRepository {
        val repository = SavedThreadRepository(fileSystem, baseDirectory = "autosaved_threads_$storageId")
        val savedThread = SavedThread(
            threadId = threadId,
            boardId = boardId,
            boardName = "虹裏 img",
            title = "thread $threadId",
            storageId = storageId,
            thumbnailPath = "thumb/1s.jpg",
            savedAt = savedAt,
            postCount = 1,
            imageCount = 1,
            videoCount = 0,
            totalSize = 30L,
            status = SaveStatus.COMPLETED
        )
        repository.saveIndex(
            SavedThreadIndex(
                threads = listOf(savedThread),
                totalSize = 30L,
                lastUpdated = savedAt
            )
        ).getOrThrow()
        val metadata = SavedThreadMetadata(
            threadId = threadId,
            boardId = boardId,
            boardName = "虹裏 img",
            boardUrl = "https://may.2chan.net/b/",
            title = "thread $threadId",
            storageId = storageId,
            savedAt = savedAt,
            expiresAtLabel = null,
            posts = listOf(
                SavedPost(
                    id = threadId,
                    order = 1,
                    author = null,
                    subject = null,
                    timestamp = "now",
                    messageHtml = "body",
                    originalImageUrl = "https://example.com/src/1.jpg",
                    localImagePath = "src/1.jpg",
                    originalVideoUrl = null,
                    localVideoPath = null,
                    originalThumbnailUrl = "https://example.com/thumb/1s.jpg",
                    localThumbnailPath = "thumb/1s.jpg"
                )
            ),
            totalSize = 30L,
            rawHtmlPath = "$threadId.htm"
        )
        fileSystem.writeString(
            "autosaved_threads_$storageId/$storageId/metadata.json",
            json.encodeToString(metadata)
        ).getOrThrow()
        fileSystem.writeString("autosaved_threads_$storageId/$storageId/$threadId.htm", "<html>$threadId</html>").getOrThrow()
        fileSystem.writeBytes("autosaved_threads_$storageId/$storageId/thumb/1s.jpg", byteArrayOf(1, 2)).getOrThrow()
        fileSystem.writeBytes("autosaved_threads_$storageId/$storageId/src/1.jpg", byteArrayOf(1, 2, 3)).getOrThrow()
        return repository
    }

    private fun historyEntry(threadId: String, visited: Long, readIndex: Int = 0, boardId: String = "img"): ThreadHistoryEntry {
        return ThreadHistoryEntry(
            threadId = threadId,
            boardId = boardId,
            title = "thread $threadId",
            titleImageUrl = "",
            boardName = "虹裏 img",
            boardUrl = "https://may.2chan.net/b/res/$threadId.htm",
            lastVisitedEpochMillis = visited,
            replyCount = 1,
            lastReadItemIndex = readIndex,
            lastReadItemOffset = readIndex * 10
        )
    }
}
