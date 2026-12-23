package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.Post
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The viewer opens on the picture of the post it was pressed in, and keeps showing only what the thread still shows. */
class FtutterOpenedMediaTest {
    private val url = "https://may.2chan.net/b/"
    private val linked = "https://dec.2chan.net/up2/src/fu1234567.png"
    private fun post(id: String, deleted: Boolean = false, body: String = "本文") = Post(id, author = null, subject = null, timestamp = "",
        messageHtml = body, imageUrl = "${url}src/$id.png", thumbnailUrl = null, isDeleted = deleted)

    @Test fun aLinkInTwoPostsOpensInThePostItWasPressedIn() {
        val posts = listOf(post("100"), post("101", body = linked), post("102", body = linked))
        val media = ftutterMediaPosts(posts, excludeDeleted = false)
        for (id in listOf("101", "102")) {
            val opened = ftutterPictureOf(media, id, linked)
            assertEquals(id, opened?.postNo)
            assertEquals(linked, opened?.ftutterPictureId()?.url)
        }
        assertEquals("${url}src/102.png", ftutterPictureOf(media, "102", null)?.ftutterPictureId()?.url, "the post's own picture")
        assertNull(ftutterPictureOf(media, "102", "${url}src/none.png"))
        assertNull(ftutterPictureOf(media, "999", null))
    }

    @Test fun aPostDeletedOrGoneSinceLeavesTheViewerButNotTheOneOpened() {
        val posts = listOf(post("100"), post("101"), post("102"), post("103"))
        val media = ftutterMediaPosts(posts, excludeDeleted = true, keepPostId = "101")
        val opened = FtutterOpenedMedia(media, requireNotNull(ftutterPictureOf(media, "101", null)), keepPostId = "101")
        fun shown(now: List<Post>, ng: Set<String> = emptySet(), excludeDeleted: Boolean = true) = opened.shownNow(now, ng, excludeDeleted).map { it.postNo }
        assertEquals(listOf("100", "101", "102", "103"), shown(posts))
        val after = listOf(post("100"), post("101", deleted = true), post("102", deleted = true)) // No.103 is gone from the thread
        assertEquals(listOf("100", "101"), shown(after))
        assertEquals(listOf("100", "101", "102", "103"), shown(after, excludeDeleted = false), "with the setting off all stay")
        assertEquals(listOf("100"), shown(after, ng = setOf("101")), "NG hides the opened one too")
    }
}
