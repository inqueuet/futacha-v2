package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.RenameOutcome
import com.valoser.futacha.shared.util.WRITE_JOURNAL_DIRECTORY
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A ZIP the person cancels just as it takes its name is saved, and the caller is told so. The call itself still ends
 * with the cancel (the way back from the save's thread checks for it), so the caller's "cancelled" message used to say
 * the ZIP was not saved although it was there. The notice runs before that point.
 */
class ZipCommitAgainstCancelTest {
    /** [inner], with the caller's job cancelled inside the swap that gives the ZIP its name. */
    private class CancelAtTheSwap(private val inner: InMemoryFileSystem) : FileSystem by inner {
        var caller: Job? = null
        override suspend fun replaceAtomically(base: SaveLocation, fromRelative: String, toRelative: String): Result<Unit> =
            inner.replaceAtomically(base, fromRelative, toRelative).also { requireNotNull(caller).cancel() }
        // A media file takes a free name instead of the place of an earlier one.
        override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<RenameOutcome> =
            inner.renameIfAbsent(base, fromRelative, toRelative).also { requireNotNull(caller).cancel() }
        // One written under its own name is saved once its record is gone.
        override suspend fun delete(path: String): Result<Unit> =
            inner.delete(path).also { if (path.startsWith("$WRITE_JOURNAL_DIRECTORY/")) requireNotNull(caller).cancel() }
    }

    @Test fun aCancelAsTheZipTakesItsNameStillTellsTheSavedZip() = runBlocking {
        val inner = InMemoryFileSystem()
        val fs = CancelAtTheSwap(inner)
        val client = FakeHttp(HttpStack.OkHttp) { respond("abc".encodeToByteArray(), status = 200, headers = mapOf("Content-Length" to "3")) }
        var told: ImageZipSaveResult? = null
        var endedWithTheCancel = false
        val job = launch {
            try {
                val _ = ImageZipSaveService(client.http, fs).save(
                    mediaUrls = listOf("https://may.2chan.net/b/src/a.jpg"), boardId = "may/b", threadId = "1",
                    baseDirectory = "manual", whenWritten = { told = it }
                )
            } catch (cancelled: CancellationException) {
                endedWithTheCancel = true
                throw cancelled
            }
        }
        fs.caller = job
        job.join()
        client.close()
        // The case the notice is for: the call's own answer was lost to the cancel.
        assertTrue(endedWithTheCancel, "the save's answer reached the caller; the test did not reach the case")
        val saved = assertNotNull(told, "the ZIP took its name and the caller was not told")
        assertEquals(1, saved.savedItems)
        assertTrue(inner.readBytes("manual/${saved.fileName}").getOrThrow().isNotEmpty())
    }

    /** The same for one media file of a folder save: the count a cancel message says takes in the file that is there. */
    @Test fun aCancelAsAMediaFileTakesItsNameStillTellsTheSavedFile() = aMediaFileCancelledAsItTakesItsName("1.jpg")

    /** The other way a save names its file, with a notice of its own. */
    @Test fun aCancelAsAMediaFileTakesANameOfTheTimeStillTellsTheSavedFile() = aMediaFileCancelledAsItTakesItsName(null)

    private fun aMediaFileCancelledAsItTakesItsName(name: String?) = runBlocking {
        val inner = InMemoryFileSystem()
        val fs = CancelAtTheSwap(inner)
        val client = FakeHttp(HttpStack.OkHttp) {
            respond("jpeg".encodeToByteArray(), status = 200, headers = mapOf("Content-Length" to "4", "Content-Type" to "image/jpeg"))
        }
        var told: SavedMediaFile? = null
        var endedWithTheCancel = false
        val job = launch {
            try {
                val _ = SingleMediaSaveService(client.http, fs).saveMedia(
                    mediaUrl = "https://may.2chan.net/b/src/1.jpg", boardId = "b", threadId = "1", baseDirectory = "manual",
                    storageDirectoryOverride = "f", useTypeSubdirectory = false, outputFileNameOverride = name,
                    whenWritten = { told = it }
                )
            } catch (cancelled: CancellationException) {
                endedWithTheCancel = true
                throw cancelled
            }
        }
        fs.caller = job
        job.join()
        client.close()
        assertTrue(endedWithTheCancel, "the save's answer reached the caller; the test did not reach the case")
        val saved = assertNotNull(told, "the file took its name and the caller was not told")
        assertTrue(inner.readBytes("manual/${saved.relativePath}").getOrThrow().isNotEmpty())
    }

}
