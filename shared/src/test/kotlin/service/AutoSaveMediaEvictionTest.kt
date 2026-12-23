package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.service.toThreadPage
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.selectAutoSaveEviction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.repository.AutoSaveHistoryRegistry
import com.valoser.futacha.shared.repository.evictableSavedMediaBytes
import com.valoser.futacha.shared.repository.isEvictableSavedMediaPath
import com.valoser.futacha.shared.repository.withMediaEvicted
import com.valoser.futacha.shared.repository.withoutEvictableSavedMedia
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry
import com.valoser.futacha.shared.repository.buildThreadStorageId

/**
 * 12-S2 (design part 2, 4-6): the repository cases of [AutoSaveMediaEvictionTest] (R-2b, and the removal taken up again,
 * Phase 11 audit B1). They run on the index each subclass gives: index.json, or the auto-save index tables
 * (AutoSaveMediaEvictionRoomTest).
 */
abstract class AutoSaveMediaEvictionCases {
    protected val json = Json { ignoreUnknownKeys = true }

    protected fun thread(threadId: String, savedAt: Long, totalSize: Long = 100L, mediaSize: Long? = 90L) = SavedThread(
        threadId = threadId,
        boardId = "b",
        boardName = "board",
        title = "title-$threadId",
        storageId = buildThreadStorageId("b", threadId),
        thumbnailPath = "b/thumb/$threadId.jpg",
        savedAt = savedAt,
        postCount = 1,
        imageCount = 1,
        videoCount = 1,
        totalSize = totalSize,
        status = SaveStatus.COMPLETED,
        mediaSize = mediaSize
    )

    protected fun historyEntry(threadId: String) = ThreadHistoryEntry(
        threadId = threadId,
        boardId = "b",
        title = "title-$threadId",
        titleImageUrl = "",
        boardName = "board",
        boardUrl = "https://may.2chan.net/b/futaba.php",
        lastVisitedEpochMillis = 1L,
        replyCount = 1,
        hasAutoSave = true
    )

    protected fun metadata(saved: SavedThread) = SavedThreadMetadata(
        threadId = saved.threadId,
        boardId = "b",
        boardName = "board",
        boardUrl = "https://may.2chan.net/b/futaba.php",
        title = saved.title,
        storageId = saved.storageId,
        savedAt = saved.savedAt,
        expiresAtLabel = null,
        posts = listOf(
            SavedPost(
                id = "1",
                order = 0,
                author = null,
                subject = null,
                timestamp = "",
                messageHtml = "text-${saved.threadId}",
                originalImageUrl = "https://may.2chan.net/b/src/${saved.threadId}.jpg",
                localImagePath = "b/src/${saved.threadId}.jpg",
                originalVideoUrl = "https://may.2chan.net/b/src/${saved.threadId}.mp4",
                localVideoPath = "b/videos/${saved.threadId}.mp4",
                originalThumbnailUrl = "https://may.2chan.net/b/thumb/${saved.threadId}s.jpg",
                localThumbnailPath = "b/thumb/${saved.threadId}.jpg"
            )
        ),
        totalSize = saved.totalSize
    )

    internal suspend fun SavedThreadRepository.addSaved(files: InMemoryFileSystem, saved: SavedThread) {
        val root = "$AUTO_SAVE_DIRECTORY/${saved.storageId}"
        files.writeString("$root/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), metadata(saved))).getOrThrow()
        files.writeString("$root/b/src/${saved.threadId}.jpg", "image").getOrThrow()
        files.writeString("$root/b/videos/${saved.threadId}.mp4", "video").getOrThrow()
        files.writeString("$root/b/thumb/${saved.threadId}.jpg", "thumb").getOrThrow()
        addThreadToIndex(saved, startedAtMillis = Long.MAX_VALUE).getOrThrow()
    }

    @Test
    fun aThreadInTheHistoryLosesOnlyItsMediaAndKeepsItsText() = runBlocking {
        val files = InMemoryFileSystem()
        AutoSaveHistoryRegistry.publish(files, listOf(historyEntry("1")), everyEntryRead = true)
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.autoSaveTotalByteLimit = 250L
        val old = thread("1", savedAt = 100L)
        repository.addSaved(files, old)
        repository.addSaved(files, thread("2", savedAt = 200L))

        repository.addSaved(files, thread("3", savedAt = 300L))

        assertEquals(listOf("3", "2", "1"), repository.getAllThreads().map { it.threadId })
        val row = repository.getAllThreads().single { it.threadId == "1" }
        assertTrue(row.mediaEvicted)
        assertEquals(0L, row.mediaSize)
        assertEquals(10L, row.totalSize)
        assertEquals(210L, repository.getTotalSize())
        val root = "$AUTO_SAVE_DIRECTORY/${old.storageId}"
        assertFalse(files.exists("$root/b/src/1.jpg"))
        assertFalse(files.exists("$root/b/videos/1.mp4"))
        assertTrue(files.exists("$root/b/thumb/1.jpg"))
        // The text stays, and the posts show their media from the original URLs.
        val kept = json.decodeFromString(SavedThreadMetadata.serializer(), files.readString("$root/metadata.json").getOrThrow())
        assertEquals("text-1", kept.posts.single().messageHtml)
        assertNull(kept.posts.single().localImagePath)
        assertNull(kept.posts.single().localVideoPath)
        assertEquals("b/thumb/1.jpg", kept.posts.single().localThumbnailPath)
        assertEquals(10L, kept.totalSize)
        val post = kept.toThreadPage(files).posts.single()
        assertEquals("https://may.2chan.net/b/src/1.jpg", post.imageUrl)
    }

    // Phase 11 audit B1: the row already counts the media as removed, so a removal that did not finish has to be
    // taken up again. Both ways it used to stop left the files on disk for good, over the size limit.
    @Test
    fun aRemovalThatOutlastsTheWaitContinuesInTheBackground() = runBlocking {
        val files = InMemoryFileSystem()
        AutoSaveHistoryRegistry.publish(files, listOf(historyEntry("1")), everyEntryRead = true)
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.autoSaveTotalByteLimit = 250L
        repository.replacedStorageCleanupWaitMillis = 20L
        val old = thread("1", savedAt = 100L)
        repository.addSaved(files, old)
        repository.addSaved(files, thread("2", savedAt = 200L))
        val root = "$AUTO_SAVE_DIRECTORY/${old.storageId}"
        val acquired = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // The thread's folder is busy (it is being read or saved) for longer than the save waits.
        val holder = launch {
            ThreadStorageLockRegistry.withStorageLock(repository.storageLockKey(buildThreadStorageId("b", "1"))) {
                acquired.complete(Unit)
                release.await()
            }
        }
        acquired.await()

        repository.addSaved(files, thread("3", savedAt = 300L))

        assertTrue(repository.getAllThreads().single { it.threadId == "1" }.mediaEvicted)
        assertTrue(files.exists("$root/b/src/1.jpg"))
        release.complete(Unit)
        holder.join()
        withTimeout(5_000L) { while (files.exists("$root/b/src/1.jpg") || files.exists("$root/b/videos/1.mp4")) delay(5) }
        assertTrue(files.exists("$root/b/thumb/1.jpg"))
    }

    @Test
    fun mediaLeftByARemovalTheProcessDidNotFinishAreRemovedByTheNextProcess() = runBlocking {
        val files = InMemoryFileSystem()
        AutoSaveHistoryRegistry.publish(files, listOf(historyEntry("1")), everyEntryRead = true)
        val first = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        first.autoSaveTotalByteLimit = 250L
        val old = thread("1", savedAt = 100L)
        first.addSaved(files, old)
        first.addSaved(files, thread("2", savedAt = 200L))
        first.addSaved(files, thread("3", savedAt = 300L))
        val root = "$AUTO_SAVE_DIRECTORY/${old.storageId}"
        assertFalse(files.exists("$root/b/src/1.jpg"))
        // As a process that ended after the row and the metadata were written and before the folders were removed.
        files.writeString("$root/b/src/1.jpg", "image").getOrThrow()
        files.writeString("$root/b/videos/1.mp4", "video").getOrThrow()

        val next = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        next.autoSaveTotalByteLimit = 10_000L
        next.addSaved(files, thread("4", savedAt = 400L, totalSize = 1L, mediaSize = 0L))

        withTimeout(5_000L) { while (files.exists("$root/b/src/1.jpg") || files.exists("$root/b/videos/1.mp4")) delay(5) }
        assertTrue(files.exists("$root/b/thumb/1.jpg"))
        assertTrue(files.exists("$root/metadata.json"))
        // Nobody else's pictures: thread 4 was saved with its own a moment ago.
        assertTrue(files.exists("$AUTO_SAVE_DIRECTORY/${buildThreadStorageId("b", "4")}/b/src/4.jpg"))
    }

    @Test
    fun aThreadNotInTheHistoryIsRemovedWholeAsBefore() = runBlocking {
        val files = InMemoryFileSystem()
        AutoSaveHistoryRegistry.publish(files, listOf(historyEntry("2")), everyEntryRead = true)
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.autoSaveTotalByteLimit = 250L
        val old = thread("1", savedAt = 100L)
        repository.addSaved(files, old)
        repository.addSaved(files, thread("2", savedAt = 200L))

        repository.addSaved(files, thread("3", savedAt = 300L))

        assertEquals(listOf("3", "2"), repository.getAllThreads().map { it.threadId })
        assertFalse(files.exists("$AUTO_SAVE_DIRECTORY/${old.storageId}"))
        assertFalse(repository.getAllThreads().any { it.mediaEvicted })
    }

    @Test
    fun anOldRowWithoutAMediaSizeIsRemovedWholeEvenInTheHistory() = runBlocking {
        val files = InMemoryFileSystem()
        AutoSaveHistoryRegistry.publish(files, listOf(historyEntry("1")), everyEntryRead = true)
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.autoSaveTotalByteLimit = 250L
        val old = thread("1", savedAt = 100L, mediaSize = null)
        repository.addSaved(files, old)
        repository.addSaved(files, thread("2", savedAt = 200L))

        repository.addSaved(files, thread("3", savedAt = 300L))

        assertEquals(listOf("3", "2"), repository.getAllThreads().map { it.threadId })
        assertFalse(files.exists("$AUTO_SAVE_DIRECTORY/${old.storageId}"))
    }

}

/** v1 review R-2b: over the auto-save size limit, a thread in the history loses only its pictures and videos. */
class AutoSaveMediaEvictionTest : AutoSaveMediaEvictionCases() {
    // Phase 11 audit: after the media are removed, あいもげ's second and third attachments pointed at their local
    // thumbnail instead of the original URL.
    @Test
    fun extraAttachmentsOfASaveWithoutMediaShowTheirOriginalUrls() = runBlocking {
        val files = InMemoryFileSystem()
        val saved = thread("1", savedAt = 100L)
        val extra = com.valoser.futacha.shared.model.SavedAttachment(
            originalUrl = "https://example.com/b/src/extra.mp4",
            localPath = "b/videos/extra.mp4",
            originalThumbnailUrl = "https://example.com/b/thumb/extras.jpg",
            localThumbnailPath = "b/thumb/extras.jpg"
        )
        val full = metadata(saved).let { it.copy(posts = it.posts.map { post -> post.copy(extraAttachments = listOf(extra)) }) }

        // With its files the save shows them.
        val kept = full.toThreadPage(files).posts.single().attachments
        assertTrue(kept[1].url.endsWith("b/videos/extra.mp4"), kept[1].url)

        val (stripped, folders) = withoutEvictableSavedMedia(full)
        assertEquals(setOf("b/src", "b/videos"), folders)
        val shown = stripped.toThreadPage(files).posts.single().attachments
        assertEquals("https://example.com/b/src/extra.mp4", shown[1].url)
        // The small thumbnail stays on disk and is still what the list shows.
        assertTrue(shown[1].thumbnailUrl.orEmpty().endsWith("b/thumb/extras.jpg"), shown[1].thumbnailUrl)
    }

    @Test
    fun theTextOfThreadsInTheHistoryStaysEvenOverTheLimit() {
        val threads = listOf(
            thread("1", savedAt = 100L).withMediaEvicted(),
            thread("2", savedAt = 200L),
            thread("3", savedAt = 300L, mediaSize = 0L)
        )
        val eviction = selectAutoSaveEviction(threads, maxTotalBytes = 5L, isProtected = { false }, isInHistory = { true })
        assertEquals(emptySet(), eviction.removed)
        assertEquals(setOf("2"), eviction.mediaOnly.map { it.threadId }.toSet())
    }

    /** The history not read yet, or read with rows missing, was taken for "no thread is in it": their texts went. */
    @Test
    fun aHistoryNotKnownKeepsEveryTextAndTakesOnlyTheMedia() = runBlocking {
        for (state in listOf("not read", "read with rows missing")) {
            val files = InMemoryFileSystem()
            if (state != "not read") AutoSaveHistoryRegistry.publish(files, listOf(historyEntry("9")), everyEntryRead = false)
            val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
            repository.autoSaveTotalByteLimit = 250L
            for (id in 1..3) repository.addSaved(files, thread("$id", savedAt = id * 100L))
            assertEquals(listOf("3", "2", "1"), repository.getAllThreads().map { it.threadId }, state)
            assertTrue(repository.getAllThreads().single { it.threadId == "1" }.mediaEvicted, state)
        }
        val unsized = selectAutoSaveEviction(listOf(thread("1", savedAt = 1L, mediaSize = null)), maxTotalBytes = 5L,
            isProtected = { false }, isInHistory = { null })
        assertEquals(emptySet(), unsized.removed)
        assertTrue(unsized.mediaOnly.isEmpty())
    }

    @Test
    fun anIndexWrittenBeforeR2bStillReads() {
        val old = """{"threadId":"1","boardId":"b","boardName":"board","title":"t","thumbnailPath":null,"savedAt":1,""" +
            """"postCount":1,"imageCount":0,"videoCount":0,"totalSize":10,"status":"COMPLETED"}"""
        val row = json.decodeFromString(SavedThread.serializer(), old)
        assertNull(row.mediaSize)
        assertFalse(row.mediaEvicted)
    }

    @Test
    fun onlySrcAndVideosAreCountedAsMedia() {
        assertEquals(
            5L,
            evictableSavedMediaBytes(listOf("b/src/1.jpg" to 2L, "b/videos/1.mp4" to 3L, "b/thumb/1.jpg" to 7L, "b/src/1.jpg" to 2L))
        )
        assertFalse(isEvictableSavedMediaPath("b/src/../metadata.json"))
        assertFalse(isEvictableSavedMediaPath("/data/b/src/1.jpg"))
    }
}
