package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.buildCompatManualImageFolderName
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** v1 review R-1c: a media-only save keeps the failed media, lists them, and a retry saves just those. */
class FutachaMediaOnlyRetryTest {
    private val page = ThreadPage("1", "b", null, null, (0..3).map {
        Post(id = "$it", order = it, author = "", subject = "", timestamp = "", messageHtml = "",
            imageUrl = "https://example.invalid/src/$it.jpg", thumbnailUrl = null)
    })

    /** 2.jpg fails until [healed] is set. */
    private fun client(healed: AtomicBoolean, requested: MutableList<String>) = FakeHttp(HttpStack.OkHttp) { request ->
        requested += request.encodedPath
        if (request.encodedPath.endsWith("/2.jpg") && !healed.get()) respondError(503)
        else {
            val body = request.encodedPath.encodeToByteArray()
            respond(body, headers = mapOf("Content-Length" to body.size.toString()))
        }
    }

    @Test
    fun folderSaveListsTheFailedMediaAndTheRetrySavesOnlyThem() = runBlocking {
        val fs = InMemoryFileSystem()
        val healed = AtomicBoolean(false)
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        client(healed, requested).use { client ->
            val first = runFutachaMediaOnlySave(FutachaMediaOnlySaveKind.FOLDER, page, "b", "may", "test",
                SaveLocation.Path("manual"), client.http, fs, MutableStateFlow<SaveProgress?>(null), whenZipWritten = {})
            assertEquals(listOf("https://example.invalid/src/2.jpg"), first.failedUrls)
            assertTrue("成功3件 / 失敗1件" in first.message, first.message)
            assertTrue("保存できなかったメディア:\n・No.2（レス2） 2.jpg" in first.message, first.message)

            healed.set(true)
            requested.clear()
            val retry = runFutachaMediaOnlySave(FutachaMediaOnlySaveKind.FOLDER, page, "b", "may", "test",
                SaveLocation.Path("manual"), client.http, fs, MutableStateFlow<SaveProgress?>(null),
                onlyUrls = first.failedUrls, retryAttempt = 1, whenZipWritten = {})
            assertEquals(listOf("/src/2.jpg"), requested.toList())
            assertEquals(emptyList(), retry.failedUrls)
            assertTrue("成功1件 / 失敗0件" in retry.message, retry.message)
            val folder = buildCompatManualImageFolderName("may", "test", "1")
            assertContentEquals("/src/2.jpg".encodeToByteArray(), fs.readBytes("manual/$folder/2.jpg").getOrThrow())
        }
    }

    @Test
    fun zipRetryWritesItsOwnArchiveAndKeepsTheFirst() = runBlocking {
        val fs = InMemoryFileSystem()
        val healed = AtomicBoolean(false)
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        client(healed, requested).use { client ->
            val first = runFutachaMediaOnlySave(FutachaMediaOnlySaveKind.ZIP, page, "b", "may", "test",
                SaveLocation.Path("manual"), client.http, fs, MutableStateFlow<SaveProgress?>(null), whenZipWritten = {})
            assertEquals(listOf("https://example.invalid/src/2.jpg"), first.failedUrls)
            assertTrue("保存できなかったメディア:\n・No.2（レス2） 2.jpg" in first.message, first.message)
            healed.set(true)
            val retry = runFutachaMediaOnlySave(FutachaMediaOnlySaveKind.ZIP, page, "b", "may", "test",
                SaveLocation.Path("manual"), client.http, fs, MutableStateFlow<SaveProgress?>(null),
                onlyUrls = first.failedUrls, retryAttempt = 1, whenZipWritten = {})
            assertTrue("b_1_retry1_media.zip を保存しました 成功1件 / 失敗0件" in retry.message, retry.message)
            assertTrue(fs.exists("manual/b_1_media.zip"))
            assertTrue(fs.exists("manual/b_1_retry1_media.zip"))
        }
    }

    @Test
    fun theFailedListNamesAFewAndCountsTheRest() {
        assertEquals("", compatFailedMediaListNote(emptyList(), emptyMap()))
        val urls = (1..12).map { "https://may.2chan.net/b/src/$it.jpg?x=1" }
        val note = compatFailedMediaListNote(urls, emptyMap())
        assertTrue(note.startsWith("\n保存できなかったメディア:\n・1.jpg\n・2.jpg"), note)
        assertTrue(note.endsWith("・10.jpg\nほか2件"), note)
    }

    /** The post each failed picture is of: its number to look for and its place, or the place alone where ids are no numbers. */
    @Test
    fun theFailedListSaysWhichPostEachPictureIsOf() {
        fun post(position: Int, no: String, vararg pictures: String) = com.valoser.futacha.shared.classic.ClassicPostSnapshot(
            position = position, postNo = no, timestamp = "", messageHtml = "", imageUrl = pictures.first(),
            attachments = pictures.map { com.valoser.futacha.shared.model.PostAttachment(it) })
        val labels = compatMediaPostLabels(listOf(post(0, "100", "https://x/op.jpg"), post(12, "123", "https://x/a.jpg", "https://x/b.jpg"),
            post(13, "01a2a032-0ef8", "https://x/c.jpg"), post(14, "130", "https://x/a.jpg")))
        assertEquals("\n保存できなかったメディア:\n・No.100（スレ本文） op.jpg\n・No.123（レス12） a.jpg\n・No.123（レス12） b.jpg\n・レス13 c.jpg\n・gone.jpg",
            compatFailedMediaListNote(listOf("op", "a", "b", "c", "gone").map { "https://x/$it.jpg" }, labels))
    }
}
