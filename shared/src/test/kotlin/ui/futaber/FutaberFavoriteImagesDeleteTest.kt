package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Audit 36: removing a favourite could leave its kept pictures for good. A failed delete was ignored (and nothing
 * tries again, since the favourite is gone), and a cancelled effect dropped the deletion half way.
 */
class FutaberFavoriteImagesDeleteTest {
    @Test
    fun aFailedDeleteIsReportedNotIgnored() = runBlocking {
        val base = InMemoryFileSystem()
        val folder = futaberFavoriteImagesFolder("b", "1")
        base.writeBytes("$folder/a.jpg", byteArrayOf(1))
        val failing = object : FileSystem by base {
            override suspend fun deleteRecursively(path: String): Result<Unit> = Result.failure(IllegalStateException("busy"))
        }
        assertFalse(futaberDeleteFavoriteImages(failing, "b", "1"))
        assertTrue(futaberDeleteFavoriteImages(base, "b", "1"))
        assertFalse(base.exists(folder))
    }

    @Test
    fun aCancelledCallerStillFinishesTheDeletion() = runBlocking {
        val base = InMemoryFileSystem()
        val folder = futaberFavoriteImagesFolder("b", "2")
        base.writeBytes("$folder/a.jpg", byteArrayOf(1))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var deleted = 0
        val slow = object : FileSystem by base {
            override suspend fun deleteRecursively(path: String): Result<Unit> {
                entered.complete(Unit)
                release.await()
                deleted++
                return base.deleteRecursively(path)
            }
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { futaberDeleteFavoriteImages(slow, "b", "2") }
        entered.await()
        job.cancel()
        release.complete(Unit)
        job.join()
        assertEquals(1, deleted)
        assertFalse(base.exists(folder))
    }
}
