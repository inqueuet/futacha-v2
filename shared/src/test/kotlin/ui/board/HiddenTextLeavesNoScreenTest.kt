package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ai.ThreadSummaryInput
import com.valoser.futacha.shared.ai.buildPostModerationBody
import com.valoser.futacha.shared.ai.openAiPostText
import com.valoser.futacha.shared.ai.openAiSummaryText
import com.valoser.futacha.shared.classic.classicGoogleSearchTerms
import com.valoser.futacha.shared.classic.classicSelectablePostBodyLines
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.ui.board.thread.buildQuoteSelectionItems
import com.valoser.futacha.shared.ai.ShownPosts
import com.valoser.futacha.shared.ui.ftutter.FtutterQuoteText
import com.valoser.futacha.shared.ui.futaber.futaberPostPlainText
import com.valoser.futacha.shared.ui.futaber.futaberQuoteBody
import com.valoser.futacha.shared.ui.toshiaki.toshiakiReadAloudText
import com.valoser.futacha.shared.util.POST_HIDDEN_TEXT_MARK
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.watch.toWatchPreviewPosts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * あいもげ's hidden text leaves the screen nowhere: every quote, copy, search term, read-aloud, watch preview and AI input
 * of a body with hidden text has the mark (or nothing) where the hidden words were. Before, a quote, a copy, the watch and
 * the AI took the hidden words as plain text (the screen alone covered them).
 */
class HiddenTextLeavesNoScreenTest {
    private val secret = "ひみつのことば"
    private val html = "見える行<br>答えは<span class=\"aimoge-spoiler\">$secret</span>です"
    private fun post(id: String = "1", body: String = html, isolated: Boolean = false) = Post(
        id = id, author = null, subject = null, timestamp = "", messageHtml = body, imageUrl = null, thumbnailUrl = null,
        isIsolated = isolated
    )
    private fun snapshot() = ThreadPage(
        threadId = "1", boardTitle = null, expiresAtLabel = null, deletedNotice = null, posts = listOf(post())
    ).toCompatThreadSnapshot("tab", 1L).posts.first()

    private fun assertNoSecret(text: String, what: String, marked: Boolean = true) {
        assertFalse(secret in text, "$what: $text")
        if (marked) assertTrue(POST_HIDDEN_TEXT_MARK in text, "$what keeps the mark where the words were: $text")
    }

    @Test
    fun thePartSaysWhatEachReaderGets() {
        assertEquals(html, postBodyHtmlFor(html, PostTextUse.ON_SCREEN))
        assertEquals("見える行<br>答えは${POST_HIDDEN_TEXT_MARK}です", postBodyHtmlFor(html, PostTextUse.LEAVES_THE_SCREEN))
        assertEquals("見える行<br>答えはです", postBodyHtmlFor(html, PostTextUse.SPOKEN))
        val plain = "ふつうの<b>本文</b>"
        PostTextUse.entries.forEach { assertEquals(plain, postBodyHtmlFor(plain, it)) }
    }

    @Test
    fun noQuoteOrCopyOfAnyModeTakesTheHiddenWords() {
        assertNoSecret(classicSelectablePostBodyLines(snapshot()).joinToString("\n"), "としあきの引用")
        assertNoSecret(classicGoogleSearchTerms(snapshot()).joinToString(" "), "としあきの検索語", marked = false)
        assertNoSecret(futaberQuoteBody(post()), "ふたばー風の引用")
        assertNoSecret(futaberPostPlainText(post()), "ふたばー風のコピー")
        assertNoSecret(FtutterQuoteText.of(post()).body, "ふたったー風の引用")
        assertNoSecret(buildQuoteSelectionItems(post()).joinToString("\n") { it.content }, "ふたちゃの引用")
    }

    @Test
    fun readAloudLeavesTheHiddenWordsOut() {
        val spoken = toshiakiReadAloudText(snapshot())
        assertNoSecret(spoken, "読み上げ", marked = false)
        assertFalse(POST_HIDDEN_TEXT_MARK in spoken)
    }

    @Test
    fun theWatchAndEveryAiGetTheMark() {
        val previews = listOf(post("1"), post("2", isolated = true)).toWatchPreviewPosts(maxPosts = 5, maxTextLength = 200)
        assertEquals(listOf("1"), previews.map { it.postId }, "an isolated post is not previewed")
        assertNoSecret(previews.single().text, "時計のプレビュー")
        assertNoSecret(openAiPostText(post()), "外部 AI の本文")
        assertNoSecret(buildPostModerationBody(html), "AI の判定の本文")
        val summaryPosts = ShownPosts.of(listOf(post("1"), post("2", body = "NGで隠したレス")), withheld = com.valoser.futacha.shared.classic.withheldIds(setOf("2")))
        assertEquals(listOf("1"), summaryPosts.posts.map { it.id }, "a post NG hides is not summarized")
        assertNoSecret(openAiSummaryText(ThreadSummaryInput("1", "題", summaryPosts)), "要約に送る文")
        assertNoSecret(summaryPosts.posts.single().messageHtml, "端末内の要約に渡す本文")
    }

    /** A title is stored, listed, told to the watch and to the AI: one inferred from a body has the mark too. */
    @Test
    fun noTitleTakesTheHiddenWords() {
        val op = post(body = "<span class=\"aimoge-spoiler\">$secret</span>の話")
        assertNoSecret(com.valoser.futacha.shared.parser.resolveThreadTitle(op), "スレの題")
        assertNoSecret(com.valoser.futacha.shared.parser.extractFirstLineFromBody(op).orEmpty(), "本文の1行目")
        assertNoSecret(com.valoser.futacha.shared.ui.ftutter.ftutterThreadTitle(null, op), "ふたったー風の題")
        assertNoSecret(com.valoser.futacha.shared.ui.ftutter.ftutterJoinedBody(op).orEmpty(), "ふたったー風の1行の本文")
    }
}
