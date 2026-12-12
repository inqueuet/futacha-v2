package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.futaber.mht.MhtTestFileSystem
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Keeping a favourite's pictures tells when none of them could be kept, and how many were missed otherwise. */
class FavoriteImagesResultTest {
    private val post = Post(
        "324989", 0, null, null, "test", null, "hello",
        "https://may.2chan.net/27/src/1.jpg", "https://may.2chan.net/27/thumb/1s.jpg"
    )

    @Test
    fun noPictureKeptIsAFailure() = runBlocking<Unit> {
        var calls = 0
        val fake = FakeHttp(HttpStack.OkHttp) { calls++; respond("", 404) }
        try {
            val result = futaberSaveFavoriteImages(
                fake.http, MhtTestFileSystem(), "may27", "test", "https://may.2chan.net/27/", "324989", "test",
                listOf(post), FutaberFavoriteImageChoice.Full
            )
            assertTrue(calls > 0)
            assertTrue(result.isFailure, "all pictures failed, yet: $result")
        } finally {
            fake.close()
        }
    }

    @Test
    fun nothingToKeepIsNotAFailure() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) { respond("", 404) }
        try {
            val result = futaberSaveFavoriteImages(
                fake.http, MhtTestFileSystem(), "may27", "test", "https://may.2chan.net/27/", "324989", "test",
                listOf(post), FutaberFavoriteImageChoice.None
            )
            assertEquals(0, result.getOrThrow())
        } finally {
            fake.close()
        }
    }

    @Test
    fun somePicturesKeptTellsHowManyWereMissed() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) { request ->
            if (request.url.contains("thumb")) respond(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10), 200, mapOf("Content-Type" to "image/jpeg"))
            else respond("", 404)
        }
        try {
            val result = futaberSaveFavoriteImages(
                fake.http, MhtTestFileSystem(), "may27", "test", "https://may.2chan.net/27/", "324989", "test",
                listOf(post), FutaberFavoriteImageChoice.Full
            )
            assertEquals(1, result.getOrThrow())
        } finally {
            fake.close()
        }
    }

    /** The same picture in two posts is fetched once: all of them failing is still a failure. */
    @Test
    fun theSamePictureInTwoPostsFailingIsAFailure() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) { respond("", 404) }
        try {
            val result = futaberSaveFavoriteImages(
                fake.http, MhtTestFileSystem(), "may27", "test", "https://may.2chan.net/27/", "324989", "test",
                listOf(post, post.copy(id = "324990")), FutaberFavoriteImageChoice.Full
            )
            assertTrue(result.isFailure, "all pictures failed, yet: $result")
        } finally {
            fake.close()
        }
    }

    /** Two saves of one favourite in a row: taking it off stops both, not just the last. */
    @Test
    fun takingTheFavouriteOffStopsEverySave() = runBlocking<Unit> {
        val first = kotlinx.coroutines.Job()
        val second = kotlinx.coroutines.Job()
        try {
            futaberTrackFavoriteImageSave("may27", "100", first)
            futaberTrackFavoriteImageSave("may27", "100", second)
            futaberDeleteFavoriteImages(MhtTestFileSystem(), "may27", "100")
            assertTrue(!first.isActive && !second.isActive, "first=${first.isActive} second=${second.isActive}")
        } finally {
            first.cancel()
            second.cancel()
        }
    }

    /**
     * Taken off and put back at once: the removal waits for the old save to stop, the new save writes meanwhile, and
     * the removal (now older than the new favourite) leaves the new pictures. Nothing is left noted afterwards.
     */
    @Test
    fun aFavouritePutBackKeepsItsNewPictures() = runBlocking<Unit> {
        val fs = MhtTestFileSystem()
        val folder = futaberFavoriteImagesFolder("may27", "200")
        val stopping = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val old = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { stopping.complete(Unit); release.await() }
            }
        }
        futaberTrackFavoriteImageSave("may27", "200", old)
        old.start()
        kotlinx.coroutines.yield()
        val removal = async { futaberDeleteFavoriteImages(fs, "may27", "200") }
        kotlinx.coroutines.withTimeout(3_000) { stopping.await() }
        val next = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            fs.createDirectory(folder).getOrThrow()
            fs.writeBytes("$folder/new.jpg", byteArrayOf(42)).getOrThrow()
        }
        futaberTrackFavoriteImageSave("may27", "200", next)
        next.start()
        next.join()
        release.complete(Unit)
        old.join()
        assertTrue(removal.await())
        assertTrue(fs.exists("$folder/new.jpg"), "the old removal took the new pictures")
        assertTrue(futaberFavoriteImageWork.keysInUse().isEmpty(), "left noted: ${futaberFavoriteImageWork.keysInUse()}")
        // Taken off again with nothing after it: the folder goes.
        assertTrue(futaberDeleteFavoriteImages(fs, "may27", "200"))
        assertTrue(!fs.exists(folder))
        assertTrue(futaberFavoriteImageWork.keysInUse().isEmpty())
    }

    /** Thumbnails that come only in part (206) are not kept as if whole. */
    @Test
    fun partOfAPictureIsNotKept() = runBlocking<Unit> {
        val fake = FakeHttp(HttpStack.OkHttp) {
            val bytes = ByteArray(4096) { 42 }.also { it[0] = (-1).toByte(); it[1] = (-40).toByte(); it[2] = (-1).toByte() }
            respond(bytes, 206, mapOf("Content-Range" to "bytes 0-4095/65536", "Content-Type" to "image/jpeg"))
        }
        try {
            val result = futaberSaveFavoriteImages(
                fake.http, MhtTestFileSystem(), "may27", "test", "https://may.2chan.net/27/", "324989", "test",
                listOf(post.copy(imageUrl = null)), FutaberFavoriteImageChoice.Thumbnails
            )
            assertTrue(fake.requests.isNotEmpty())
            assertTrue(result.isFailure, "a part was kept: $result")
        } finally {
            fake.close()
        }
    }
}
