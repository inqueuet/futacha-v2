package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.readRecoverableSavedThreadMetadata
import com.valoser.futacha.shared.repository.recoverSavedThreadMetadata
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A saved thread comes back as it was saved, whatever each file's download did, and the index rebuilt from its
 * metadata says what the save said. Before: a file that failed lost its original address too (the post could not open
 * it), the 2nd and 3rd files went when the first had nothing, a video's small picture opened as the video, the 削除 and
 * 隔離 marks and the poster's ID were dropped, and the rebuilt index counted only the posts whose first file failed and
 * only first files.
 */
class SavedThreadRestoreSweepTest {
    private val web = "https://may.2chan.net/b"
    private enum class Answer(val status: Int) { OK(200), GONE(404), ERROR(500) }
    private class Shape(val post: Post, val answers: Map<String, Answer>)

    private fun post(n: Int, image: String?, thumb: String?, posterId: String? = null, deleted: Boolean = false,
                     isolated: Boolean = false, attachments: List<PostAttachment> = emptyList()) =
        Post(id = "$n", author = null, subject = null, timestamp = "", posterId = posterId, messageHtml = "本文$n",
            imageUrl = image, thumbnailUrl = thumb, isDeleted = deleted, isIsolated = isolated, attachments = attachments)

    private val shapes: List<Shape> = buildList {
        var n = 0
        for (ext in listOf("jpg", "webm")) for (full in Answer.entries) for (thumb in listOf(Answer.OK, Answer.ERROR)) for (marks in 0..3) {
            n++
            val image = "$web/src/$n.$ext"
            val th = "$web/thumb/${n}s.jpg"
            add(Shape(post(n, image, th, posterId = "ID:p$n".takeIf { marks % 2 == 1 }, deleted = marks >= 2, isolated = marks == 3),
                mapOf(image to full, th to thumb)))
        }
        for (first in listOf(Answer.OK, Answer.ERROR)) for (second in listOf(Answer.OK, Answer.ERROR))
            for (third in listOf(Answer.OK, Answer.ERROR)) for (thirdThumb in listOf(Answer.OK, Answer.ERROR)) {
                n++
                val a = PostAttachment("$web/src/${n}a.png", "$web/thumb/${n}a.jpg", width = 640, mimeType = "image/png")
                val b = PostAttachment("$web/src/${n}b.png", "$web/thumb/${n}b.jpg", sizeBytes = 12_345)
                val c = PostAttachment("$web/src/${n}c.mp4", "$web/thumb/${n}c.jpg", mimeType = "video/mp4")
                add(Shape(post(n, a.url, a.thumbnailUrl, attachments = listOf(a, b, c)), mapOf(
                    a.url to first, a.thumbnailUrl!! to first, b.url to second, b.thumbnailUrl!! to Answer.OK,
                    c.url to third, c.thumbnailUrl!! to thirdThumb
                )))
            }
        add(Shape(post(++n, null, null, posterId = "ID:text"), emptyMap()))
    }
    private val answers = shapes.flatMap { it.answers.entries }.associate { it.key to it.value }

    private fun type(url: String) = when (url.substringAfterLast('.')) {
        "png" -> "image/png"; "webm" -> "video/webm"; "mp4" -> "video/mp4"; else -> "image/jpeg"
    }

    private class Saved(val fs: FileSystem, val saved: com.valoser.futacha.shared.model.SavedThread)

    private fun save(downloadFullMedia: Boolean): Saved = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            val url = request.url.toString()
            val answer = answers.entries.firstOrNull { url.endsWith(it.key.substringAfter("2chan.net")) }?.value ?: Answer.ERROR
            if (answer == Answer.OK) respond("file".encodeToByteArray(), 200, mapOf("Content-Type" to type(url)))
            else respond("", answer.status)
        }
        val fs = InMemoryFileSystem()
        try {
            val saved = ThreadSaveService(client.http, fs).saveThread("1", "b", "may/b", "$web/", "T", null, shapes.map { it.post },
                isTruncated = false, baseDirectory = "manual", writeMetadata = true, rawHtmlOptions = RawHtmlSaveOptions(enable = false),
                limits = ThreadSaveLimits(downloadFullMedia = downloadFullMedia)).getOrThrow()
            Saved(fs, saved)
        } finally { client.close() }
    }

    private fun local(url: String?) = url?.startsWith("/virtual/") == true

    @Test
    fun everyPostComesBackWithEveryFileItsAddressAndItsMarks() = runBlocking {
        for (full in listOf(true, false)) {
            val (fs, saved) = save(full).let { it.fs to it.saved }
            val repository = SavedThreadRepository(fs, baseDirectory = "manual")
            val metadata = repository.readRecoverableSavedThreadMetadata(saved.storageId!!)!!
            val page = metadata.toThreadPage(fs, baseDirectory = "manual")
            for (shape in shapes) {
                val original = shape.post
                val back = page.posts.single { it.id == original.id }
                val label = "post ${original.id}, full files ${if (full) "wanted" else "not wanted"}"
                assertEquals(original.posterId, back.posterId, label)
                assertEquals(original.isDeleted, back.isDeleted, label)
                assertEquals(original.isIsolated, back.isIsolated, label)
                original.imageUrl?.let { image ->
                    val got = full && shape.answers[image] == Answer.OK
                    if (got) assertTrue(local(back.imageUrl) && back.imageUrl!!.endsWith(image.substringAfterLast('.')), "$label: ${back.imageUrl}")
                    else assertEquals(image, back.imageUrl, "$label: the original address stays")
                } ?: assertEquals(null, back.imageUrl, label)
                original.thumbnailUrl?.let { thumb ->
                    if (shape.answers[thumb] == Answer.OK) assertTrue(local(back.thumbnailUrl), label)
                    else assertEquals(thumb, back.thumbnailUrl, label)
                }
                assertEquals(original.attachments.size, back.attachments.size, "$label: every file")
                original.attachments.zip(back.attachments).forEachIndexed { i, (was, now) ->
                    val got = full && answers[was.url] == Answer.OK
                    if (i == 0) assertEquals(back.imageUrl, now.url, label)
                    else if (got) assertTrue(local(now.url) && now.url.endsWith(was.url.substringAfterLast('.')), "$label file ${i + 1}: ${now.url}")
                    else assertEquals(was.url, now.url, "$label file ${i + 1}: the original address, never its small picture")
                    assertEquals(listOf(was.width, was.sizeBytes, was.mimeType), listOf(now.width, now.sizeBytes, now.mimeType), label)
                }
            }
            val rebuilt = repository.recoverSavedThreadMetadata(saved.storageId!!)!!
            assertEquals(
                listOf(saved.status, saved.incompleteMediaCount, saved.imageCount, saved.videoCount, saved.isHtmlMissing, saved.postCount),
                listOf(rebuilt.status, rebuilt.incompleteMediaCount, rebuilt.imageCount, rebuilt.videoCount, rebuilt.isHtmlMissing, rebuilt.postCount),
                "the rebuilt index says what the save said (full files ${if (full) "wanted" else "not wanted"})"
            )
        }
    }

    /** A provider may give its documents ids that say nothing of their folder: the file is found by asking it. */
    @Test
    fun aFileInAChosenFolderIsFoundByAskingItsProviderNotByBuildingItsId() = runBlocking {
        val ids = mapOf(
            "thread/b/src/1.jpg" to "content://p/tree/root/document/8f3a",
            "thread/b/thumb/1s.jpg" to "content://p/tree/root/document/x1",
            "thread/b/src/1b.mp4" to "content://p/tree/root/document/q9"
        )
        val asked = mutableListOf<String>()
        val fs = object : FileSystem by InMemoryFileSystem() {
            override suspend fun resolveSavedFile(base: SaveLocation, relativePath: String): Result<String> {
                asked += relativePath
                return ids[relativePath]?.let { Result.success(it) } ?: Result.failure(IllegalStateException("not there"))
            }
        }
        fun saved(n: Int, image: String?) = SavedPost(
            id = "$n", order = n, author = null, subject = null, timestamp = "", messageHtml = "本文",
            originalImageUrl = "$web/src/$n.jpg", localImagePath = image, originalVideoUrl = null, localVideoPath = null,
            originalThumbnailUrl = "$web/thumb/${n}s.jpg", localThumbnailPath = image?.let { "b/thumb/${n}s.jpg" },
            extraAttachments = if (n == 1) listOf(com.valoser.futacha.shared.model.SavedAttachment("$web/src/1b.mp4", "b/src/1b.mp4")) else emptyList()
        )
        val metadata = SavedThreadMetadata("1", "b", "may/b", "$web/", "T", storageId = "thread", savedAt = 0L,
            expiresAtLabel = null, posts = listOf(saved(1, "b/src/1.jpg"), saved(2, "b/src/2.jpg")), totalSize = 0L)
        val page = metadata.toThreadPage(fs, "manual", SaveLocation.TreeUri("content://p/tree/root"))
        assertEquals("content://p/tree/root/document/8f3a", page.posts[0].imageUrl)
        assertEquals("content://p/tree/root/document/x1", page.posts[0].thumbnailUrl)
        assertEquals("content://p/tree/root/document/q9", page.posts[0].attachments[1].url)
        assertEquals("$web/src/2.jpg", page.posts[1].imageUrl, "a file the provider does not have leaves the original address")
        assertEquals(asked.distinct(), asked, "each file is asked for once")
    }
}
