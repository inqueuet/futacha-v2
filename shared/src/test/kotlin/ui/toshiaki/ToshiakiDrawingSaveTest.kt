package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.*
import kotlinx.coroutines.*
import java.io.IOException
import java.nio.file.Files
import kotlin.test.*
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ToshiakiDrawingSaveTest {
    private val drawing = ImageData(byteArrayOf(1, 2, 3, 4), "drawing.png", isHandwriting = true)

    @Test fun replyAndBuildKeepTheirTextAndPersistTheReferencedPayloadBeforeCopying() = runBlocking {
        for (build in listOf(false, true)) fixture(build) { store, fs, origin, old, root ->
            var copyObserved = false
            val tracked = object : FileSystem by fs {
                // The copy is written as a new file (never over one that is there), streamed.
                override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
                    block: suspend (com.valoser.futacha.shared.util.FileWriteSink) -> Unit): Result<Unit> {
                    val locator = checkNotNull(locator(store, origin))
                    assertNotEquals(old, locator)
                    assertContentEquals(drawing.bytes, fs.readBytes(locator).getOrThrow())
                    copyObserved = true
                    return fs.writeByteStream(base, relativePath, block)
                }
            }
            saveCompatDrawingToDraft(store, tracked, origin, drawing, 9)
            coroutineScope {
                launchCompatDrawingCopy(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this), tracked, SaveLocation.Path(root.resolve("copies").path), drawing, 9) { fail("copy failed") }
            }
            assertTrue(copyObserved)
            assertFalse(fs.exists(old))
            assertPreservedDraft(store, origin)
            val copied = root.resolve("copies").listFiles().orEmpty().single()
            assertContentEquals(drawing.bytes, copied.readBytes())
        }
    }

    @Test fun aDraftFailureRemovesOnlyTheUnreferencedNewPayloadAndDoesNotCreateACopy() = runBlocking<Unit> {
        for (build in listOf(false, true)) fixture(build) { store, fs, origin, old, root ->
            val written = mutableListOf<String>()
            val tracked = object : FileSystem by fs {
                override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> {
                    written += path
                    return fs.writeBytes(path, bytes)
                }
            }
            val failed = failingStore(store, afterCommit = false)
            assertFailsWith<IOException> {
                saveCompatDrawingToDraft(failed, tracked, origin, drawing, 9)
            }
            assertEquals(old, locator(store, origin))
            assertTrue(fs.exists(old))
            assertEquals(1, written.size)
            assertFalse(fs.exists(written.single()))
            assertFalse(root.resolve("copies").exists())
        }
    }

    @Test fun aFailureAfterCommitKeepsTheReferencedPngAndRetryStillCreatesOnlyOneCopy() = runBlocking<Unit> {
        for (build in listOf(false, true)) fixture(build) { store, fs, origin, _, root ->
            assertFailsWith<IOException> {
                saveCompatDrawingToDraft(failingStore(store, afterCommit = true), fs, origin, drawing, 9)
            }
            val committed = checkNotNull(locator(store, origin))
            assertContentEquals(drawing.bytes, fs.readBytes(committed).getOrThrow())
            assertFalse(root.resolve("copies").exists())
            saveCompatDrawingToDraft(store, fs, origin, drawing, 10)
            coroutineScope {
                launchCompatDrawingCopy(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this), fs, SaveLocation.Path(root.resolve("copies").path), drawing, 10) { fail("copy failed") }
            }
            assertEquals(1, root.resolve("copies").listFiles().orEmpty().size)
            assertContentEquals(drawing.bytes, fs.readBytes(checkNotNull(locator(store, origin))).getOrThrow())
        }
    }

    @Test fun cancellationBeforeTheDraftCommitPropagatesAndPreservesThePreviousAttachment() = runBlocking<Unit> {
        for (build in listOf(false, true)) fixture(build) { store, fs, origin, old, root ->
            val cancelled = object : ClassicStore by store {
                override suspend fun saveDraft(draft: ClassicReplyDraft): Unit = throw CancellationException("test cancellation")
                override suspend fun saveBuildDraft(draft: ClassicBuildDraft): Unit = throw CancellationException("test cancellation")
                override suspend fun editDraft(tabKey: String, edit: (ClassicReplyDraft?) -> ClassicReplyDraft?): ClassicReplyDraft? =
                    throw CancellationException("test cancellation")
                override suspend fun editBuildDraft(boardKey: String, edit: (ClassicBuildDraft?) -> ClassicBuildDraft?): ClassicBuildDraft? =
                    throw CancellationException("test cancellation")
            }
            assertFailsWith<CancellationException> {
                saveCompatDrawingToDraft(cancelled, fs, origin, drawing, 9)
            }
            assertEquals(old, locator(store, origin))
            assertTrue(fs.exists(old))
            assertFalse(root.resolve("copies").exists())
        }
    }

    @Test fun anOptionalCopyFailureReturnsAWarningAndKeepsTheSuccessfullySavedDraft() = runBlocking {
        fixture(false) { store, fs, origin, old, root ->
            val failedCopy = object : FileSystem by fs {
                override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
                    block: suspend (com.valoser.futacha.shared.util.FileWriteSink) -> Unit): Result<Unit> =
                    Result.failure(IOException("test copy failure"))
            }
            saveCompatDrawingToDraft(store, failedCopy, origin, drawing, 9)
            var failed = false
            coroutineScope {
                launchCompatDrawingCopy(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this), failedCopy, SaveLocation.Path(root.resolve("copies").path), drawing, 9) { failed = true }
            }
            assertTrue(failed)
            assertContentEquals(drawing.bytes, fs.readBytes(checkNotNull(locator(store, origin))).getOrThrow())
            assertFalse(fs.exists(old))
            assertPreservedDraft(store, origin)
        }
    }

    /** L39: the attachment is saved without waiting for the person's copy, which is written afterwards. */
    @Test fun theAttachmentDoesNotWaitForTheCopy() = runBlocking {
        fixture(false) { store, fs, origin, _, root ->
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val delayed = object : FileSystem by fs {
                override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
                    block: suspend (com.valoser.futacha.shared.util.FileWriteSink) -> Unit): Result<Unit> {
                    started.complete(Unit)
                    release.await()
                    return fs.writeByteStream(base, relativePath, block)
                }
            }
            withTimeout(5_000) { saveCompatDrawingToDraft(store, delayed, origin, drawing, 9) }
            assertContentEquals(drawing.bytes, fs.readBytes(checkNotNull(locator(store, origin))).getOrThrow())
            coroutineScope {
                val copy = checkNotNull(launchCompatDrawingCopy(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this), delayed, SaveLocation.Path(root.resolve("copies").path),
                    drawing, 9) { fail("copy failed") })
                withTimeout(5_000) { started.await() }
                assertFalse(copy.isCompleted)
                release.complete(Unit)
            }
            assertEquals(1, root.resolve("copies").listFiles().orEmpty().size)
        }
    }

    private fun failingStore(store: ClassicStore, afterCommit: Boolean) = object : ClassicStore by store {
        override suspend fun saveDraft(draft: ClassicReplyDraft) {
            if (afterCommit) store.saveDraft(draft)
            throw IOException("test draft failure")
        }
        override suspend fun saveBuildDraft(draft: ClassicBuildDraft) {
            if (afterCommit) store.saveBuildDraft(draft)
            throw IOException("test draft failure")
        }
        override suspend fun editDraft(tabKey: String, edit: (ClassicReplyDraft?) -> ClassicReplyDraft?): ClassicReplyDraft? {
            if (afterCommit) { val _ = store.editDraft(tabKey, edit) }
            throw IOException("test draft failure")
        }
        override suspend fun editBuildDraft(boardKey: String, edit: (ClassicBuildDraft?) -> ClassicBuildDraft?): ClassicBuildDraft? {
            if (afterCommit) { val _ = store.editBuildDraft(boardKey, edit) }
            throw IOException("test draft failure")
        }
    }
    private suspend fun locator(store: ClassicStore, origin: ClassicHost): String? = when (origin) {
        is ClassicHost.Post -> store.loadDraft(origin.tabKey)?.attachmentUri
        is ClassicHost.PostBuild -> store.loadBuildDraft(origin.boardKey)?.attachmentUri
        else -> null
    }
    private suspend fun assertPreservedDraft(store: ClassicStore, origin: ClassicHost) {
        val fields = when (origin) {
            is ClassicHost.Post -> checkNotNull(store.loadDraft(origin.tabKey)).let {
                assertTrue(it.attachmentIsHandwriting); listOf(it.name, it.email, it.subject, it.comment, it.deleteKey)
            }
            is ClassicHost.PostBuild -> checkNotNull(store.loadBuildDraft(origin.boardKey)).let {
                assertTrue(it.attachmentIsHandwriting); listOf(it.name, it.email, it.subject, it.comment, it.deleteKey)
            }
            else -> error("invalid fixture origin")
        }
        assertEquals(listOf("name", "email", "subject", "comment", "key"), fields)
    }
    private suspend fun fixture(build: Boolean,
        block: suspend (AndroidCompatibilityStore, FileSystem, ClassicHost, String, java.io.File) -> Unit) {
        val root = Files.createTempDirectory("futacha-m46-drawing").toFile()
        val fs = JvmFileSystem(root)
        val store = androidCompatibilityStore(fs)
        val url = "https://may.2chan.net/b/"
        val thread = "${url}res/811.htm"
        val board = compatBoardKey(url)
        val tab = compatTabKey(thread)
        try {
            store.initialize()
            store.upsertBoard(ClassicBoard(board, "fixture", url, url, 0))
            store.openTab(ClassicTab(tab, thread, thread, board, "fixture", "811", "fixture",
                insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1))
            val old = persistCompatPostAttachment(fs, if (build) "build:$board" else tab, ImageData(byteArrayOf(9), "old.png")).getOrThrow()
            if (build) store.saveBuildDraft(ClassicBuildDraft(board, "name", "email", "subject", "comment", old, false, "key", 1))
            else store.saveDraft(ClassicReplyDraft(tab, "name", "email", "subject", "comment", old, false, "key", 1))
            block(store, fs, if (build) ClassicHost.PostBuild(board) else ClassicHost.Post(tab), old, root)
        } finally { store.close(); root.deleteRecursively() }
    }
}
