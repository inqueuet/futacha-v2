package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.ui.board.thread.buildThreadAutoSavePostsFingerprint
import com.valoser.futacha.shared.ui.board.thread.threadAutoSaveMemory
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

/**
 * The screen's auto-save saves what changed and fills in what was missing; the futacha cache server's answer does not
 * stand in for a page with more replies. Before, the screen's fingerprint saw neither the 2nd and 3rd files nor the
 * 削除 mark, a partly saved page was never saved again on the screen, and a cached answer shorter than the known count
 * was taken without asking the origin.
 */
class ThreadAutoSaveOwedTest {
    private fun post(id: String, extras: List<String> = emptyList(), deleted: Boolean = false) = Post(
        id = id, author = null, subject = null, timestamp = "", messageHtml = "本文$id", imageUrl = "https://x/$id.png",
        thumbnailUrl = null, isDeleted = deleted,
        attachments = if (extras.isEmpty()) emptyList() else listOf(PostAttachment("https://x/$id.png")) + extras.map { PostAttachment(it) }
    )

    @Test
    fun theFingerprintSeesEveryFileAndTheDeleteMark() {
        val base = buildThreadAutoSavePostsFingerprint(listOf(post("1", listOf("https://x/b.png"))))
        for (changed in listOf(
            listOf(post("1", listOf("https://x/c.png"))),
            listOf(post("1", listOf("https://x/b.png", "https://x/c.mp4"))),
            listOf(post("1")),
            listOf(post("1", listOf("https://x/b.png"), deleted = true)),
        )) assertNotEquals(base, buildThreadAutoSavePostsFingerprint(changed), changed.toString())
        assertEquals(base, buildThreadAutoSavePostsFingerprint(listOf(post("1", listOf("https://x/b.png")).copy(saidaneLabel = "+3"))))
    }

    @Test
    fun aPartlySavedPageIsTriedAgainUntilATryGetsNoFurther() {
        val f = "fp"
        assertEquals(f, threadAutoSaveMemory(null, f, 0), "a complete save owes nothing")
        val first = threadAutoSaveMemory(null, f, 3)
        assertNotEquals(f, first, "a partial save is tried again")
        val better = threadAutoSaveMemory(first, f, 1)
        assertNotEquals(f, better, "a try that got further is tried again")
        assertEquals(f, threadAutoSaveMemory(better, f, 1), "a try that got no further stops")
        assertNotEquals(f, threadAutoSaveMemory(threadAutoSaveMemory(null, "other", 2), f, 2), "another page's memory is not this one's")
    }

    private fun content(posts: Int, truncated: Boolean = false) = ThreadPageContent(ThreadPage(
        threadId = "1", boardTitle = null, expiresAtLabel = null, deletedNotice = null,
        posts = (1..posts).map { Post("$it", author = null, subject = null, timestamp = "", messageHtml = "", imageUrl = null, thumbnailUrl = null) },
        isTruncated = truncated
    ))

    @Test
    fun aCachedAnswerShorterThanTheKnownCountGoesToTheOrigin() = runBlocking {
        val full = content(501)
        var asked = 0
        val origin: suspend () -> ThreadPageContent = { asked++; content(502) }
        assertSame(full, compatCacheOrOrigin(full, expectedReplyCount = 500, origin), "a full cached answer stands")
        assertEquals(0, asked)
        assertEquals(502, compatCacheOrOrigin(content(481), expectedReplyCount = 500, origin).page.posts.size)
        assertEquals(502, compatCacheOrOrigin(content(501, truncated = true), expectedReplyCount = 500, origin).page.posts.size)
        val short = content(481)
        assertSame(short, compatCacheOrOrigin(short, 500) { error("origin down") }, "the cache stays when the origin fails")
        assertSame(short, compatCacheOrOrigin(short, 500) { content(10) }, "or has less")
        assertEquals(3, compatCacheOrOrigin(null, 500) { content(3) }.page.posts.size)
    }
}
