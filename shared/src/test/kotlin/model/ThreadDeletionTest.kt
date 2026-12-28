package com.valoser.futacha.shared.model

import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore
import com.valoser.futacha.shared.ui.toshiaki.toshiakiThreadDeletionSummary
import com.valoser.futacha.shared.ui.toshiaki.toshiakiDeletedNoticeRanges
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.ui.board.thread.threadDeletionSummaryForPage
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ThreadDeletionTest {
    @Test
    fun futabaHtmlKeepsDeletionKindsThroughParserAndBothPresentations() = runBlocking {
        val kinds = PostDeletionKind.entries.take(4)
        val html = """
            <html><head><link rel="canonical" href="https://may.2chan.net/b/res/100.htm"></head>
            <body><div class="thre" data-res="100">
            <span class="cno">No.100</span><blockquote>スレ本文</blockquote>
            <span id=ddel>削除された記事が<span id=ddnum>6</span>件あります.<span id=ddbut>見る</span><br></span>
        """ + kinds.mapIndexed { index, kind ->
            """<table border=0><tr><td class=rtd><span class="cno">No.${101 + index}</span>
                <blockquote><font color="#ff0000">${kind.notice}</font><br>元の本文</blockquote></td></tr></table>"""
        }.joinToString("") + "</div></body></html>"
        val page = ThreadHtmlParserCore.parseThread(html, "https://may.2chan.net/b/res/100.htm")
        assertEquals(5, page.posts.size)
        val snapshot = page.toCompatThreadSnapshot("test", 1)
        val expected = "削除・隔離されたレス：6件（スレ主：1件／投稿者本人：1件／管理者：1件／隔離：1件／種類不明：2件）"
        assertEquals(expected, threadDeletionSummaryForPage(page))
        assertEquals(expected, toshiakiThreadDeletionSummary(snapshot))
        snapshot.posts.drop(1).forEach { post ->
            assertEquals(1, toshiakiDeletedNoticeRanges(post, post.messageHtml.toCompatPlainText()).size)
        }
    }

    @Test
    fun theAdministratorsWritingIsToldFromThePostersAndTheSites() {
        val red = "<font color=\"#ff0000\">"
        for (writing in listOf("$red<b>なー</b></font>", "<font color='#FF0000'><b>スレ立ては1日1回まで</b></font><br>", "\n<FONT color=#ff0000><B>なー<br>なー</B></FONT>\n"))
            assertTrue(isAdministratorWriting(writing), writing)
        for (other in listOf(
            "なー", "<b>なー</b>", "${red}なー</font>", "$red<b>なー</b></font>のまね", "まね$red<b>なー</b></font>", "$red<b> </b></font>",
            "&lt;b&gt;なー&lt;/b&gt;", "dice1d6=$red 4 (4)</font>", "$red<b>なー", "$red<b>なー</b>", "<font color=\"#789922\"><b>なー</b></font>"
        ) + (siteRemovalNotices + PostDeletionKind.ISOLATED.notice).map { "$red<b>$it</b></font>" })
            assertFalse(isAdministratorWriting(other), other)
        // A very long body is answered at once, whatever it holds.
        assertFalse(isAdministratorWriting("$red<b>" + "な<br>".repeat(100_000)))
    }

    @Test
    fun theAdministratorsWritingStaysReadableWhileRemovedPostsAreNot() {
        val html = "<font color=\"#ff0000\"><b>なー</b></font>"
        val posts = listOf(html, "消えた本文").mapIndexed { index, body ->
            com.valoser.futacha.shared.classic.ClassicPostSnapshot(position = index, postNo = "${index + 1}", timestamp = "", messageHtml = body, isDeleted = true)
        }
        val shown = com.valoser.futacha.shared.ui.toshiaki.presentCompatPostsForDeletedVisibility(posts, showDeletedContent = false)
        assertEquals(html, shown[0].messageHtml)
        assertFalse(shown[0].isContentRedacted)
        assertEquals(PostDeletionKind.UNKNOWN.notice, shown[1].messageHtml)
        val isolated = com.valoser.futacha.shared.ui.toshiaki.presentCompatPostsForDeletedVisibility(listOf(posts[0].copy(isIsolated = true)), false)
        assertEquals(PostDeletionKind.ISOLATED.notice, isolated.single().messageHtml)
    }

    @Test
    fun zeroAndUnknownTotalsAndQuotedNoticesAreHandledWithoutGuessing() {
        assertNull(threadDeletionSummary(null, emptyList()))
        assertNull(threadDeletionSummary("削除された記事が0件あります.見る", emptyList()))
        assertEquals("削除されたレス：12件（種類不明：12件）", threadDeletionSummary("削除された記事が12件あります.見る", emptyList()))
        assertNull(postDeletionKind("書き込みをした人によって削除されました", false, false))
        assertEquals(PostDeletionKind.UNKNOWN, postDeletionKind(">書き込みをした人によって削除されました", true, false))
        assertEquals("警告", threadNoticeWithoutDeletionCount("警告\n削除された記事が1件あります.見る"))
        assertEquals("削除されたレス：2件（投稿者本人：2件）", threadDeletionSummary("削除された記事が1件あります.見る", listOf(PostDeletionKind.AUTHOR, PostDeletionKind.AUTHOR)))
    }

    /** What the administrator leaves in place of a post, as the site sent it: no sentence, only the red word. */
    @Test
    fun theAdministratorsWordIsTheAdministratorsRemoval() = runBlocking {
        val html = """
            <html><head><link rel="canonical" href="https://may.2chan.net/b/res/100.htm"></head>
            <body><div class="thre" data-res="100"><span class="cno">No.100</span><blockquote>スレ本文</blockquote>
            <table border=0 class="deleted"><tr><td class=rtd><span class="cnm"><a href="mailto:なー">なー</a></span><span class="cno">No.101</span>
            <blockquote><font color="#ff0000"><b>なー</b></font></blockquote></td></tr></table>
            <table border=0><tr><td class=rtd><span class="cno">No.102</span><blockquote>なー</blockquote></td></tr></table></div></body></html>
        """
        val page = ThreadHtmlParserCore.parseThread(html, "https://may.2chan.net/b/res/100.htm")
        val kinds = page.posts.map { postDeletionKind(it.messageHtml.toCompatPlainText(), it.isDeleted, it.isIsolated) }
        assertEquals(listOf(null, PostDeletionKind.ADMINISTRATOR, null), kinds)
        assertEquals(PostDeletionKind.UNKNOWN, postDeletionKind("なーなー", true, false))
        assertEquals(PostDeletionKind.AUTHOR, postDeletionKind("書き込みをした人によって削除されました\nなー", true, false))
    }

    /** No reader of a body takes a sentence of the site for the poster's words, whichever sentence it is. */
    @Test
    fun everyReaderKnowsEverySentenceOfTheSite() = runBlocking {
        val notices = PostDeletionKind.entries.filter { it != PostDeletionKind.UNKNOWN }.map { it.notice }
        notices.forEach { notice ->
            val post = Post(id = "101", author = null, subject = null, timestamp = "", messageHtml = "$notice<br>元の本文", imageUrl = null, thumbnailUrl = null)
            val snapshot = com.valoser.futacha.shared.model.ThreadPage("100", null, null, null, listOf(post)).toCompatThreadSnapshot("t", 1).posts.single()
            assertEquals("元の本文", com.valoser.futacha.shared.ui.toshiaki.toshiakiReadAloudText(snapshot), notice)
            assertEquals(listOf("元の本文"), com.valoser.futacha.shared.classic.classicSelectablePostBodyLines(snapshot), notice)
            val spoken = com.valoser.futacha.shared.ui.board.thread.buildReadAloudSegments(listOf(post)).map { it.body } +
                com.valoser.futacha.shared.ui.futaber.futaberReadAloudSegments(listOf(post)).map { it.body }
            // A removed post is passed over; an isolated one is read without the sentence.
            assertEquals(if (notice == PostDeletionKind.ISOLATED.notice) listOf("元の本文", "元の本文") else emptyList(), spoken, notice)
            val copies = (1..3).map { Post(id = "$it", author = null, subject = null, timestamp = "", messageHtml = "$notice<br>${"短い"}", imageUrl = null, thumbnailUrl = null) }
            assertEquals(emptyList(), com.valoser.futacha.shared.ai.detectCopyPastePosts(listOf(post) + copies), notice)
        }
    }
}
