package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.ui.board.thread.ThreadFilterCriteria
import com.valoser.futacha.shared.ui.board.thread.ThreadFilterOption
import com.valoser.futacha.shared.ui.board.thread.ThreadFilterOutcome
import com.valoser.futacha.shared.ui.board.thread.applyThreadFilterResult
import com.valoser.futacha.shared.ui.board.thread.buildThreadFilterCacheKey
import com.valoser.futacha.shared.ui.board.thread.buildThreadPostListFingerprint
import com.valoser.futacha.shared.ui.board.thread.resolveNgOnlyThreadPage
import com.valoser.futacha.shared.ui.board.thread.resolveNormallyFilteredThreadPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * NG hides a post from the first frame, sees a body whose end changed, and tells what it hides apart from what the sheet
 * narrows. Before, the first frame showed the page NG had not looked at, a body with the same start and length kept the
 * old result, and the attachments kept a post NG came to hide while a keyword narrowed the list.
 */
class ThreadNgBeforeAndWhileNarrowedTest {
    private fun post(id: String, body: String) =
        Post(id = id, author = null, subject = null, timestamp = "", messageHtml = body, imageUrl = null, thumbnailUrl = null)
    private fun page(vararg posts: Post) =
        ThreadPage(threadId = "1", boardTitle = null, expiresAtLabel = null, deletedNotice = null, posts = posts.toList())
    private val none = ThreadFilterCriteria(emptySet(), "", emptyList(), null)
    private fun state(criteria: ThreadFilterCriteria) = com.valoser.futacha.shared.ui.board.thread.ThreadFilterComputationState(
        criteria, hasNgFilters = true, hasThreadFilters = criteria.options.isNotEmpty(), shouldComputeFullPostFingerprint = true
    )

    @Test
    fun theFirstFrameWaitsForTheFilters() {
        val shown = page(post("1", "ok"), post("2", "ngword"))
        val key = buildThreadFilterCacheKey(buildThreadPostListFingerprint(shown.posts), state(none), emptyList(), listOf("ngword"))
        assertNull(resolveNormallyFilteredThreadPage(shown, outcome = null, currentKey = key, filtersActive = true, previous = null))
        assertNull(resolveNgOnlyThreadPage(shown, outcome = null, currentKey = key, filtersActive = true))
    }

    @Test
    fun whatNgHidesIsKnownWhileAKeywordNarrowsTheList() {
        val shown = page(post("1", "ok"), post("2", "ngword keyword"), post("3", "keyword"))
        val criteria = ThreadFilterCriteria(setOf(ThreadFilterOption.Keyword), "keyword", emptyList(), null)
        val result = applyThreadFilterResult(shown, criteria, emptyList(), listOf("ngword"), ngEnabled = true)
        assertEquals(listOf(2), result.postIndices)
        assertEquals(listOf(0, 2), result.ngKeptIndices)
        val key = buildThreadFilterCacheKey(buildThreadPostListFingerprint(shown.posts), state(criteria), emptyList(), listOf("ngword"))
        val outcome = ThreadFilterOutcome(key, result, shown.posts.size)
        assertEquals(listOf("1", "3"), resolveNgOnlyThreadPage(shown, outcome, key, filtersActive = true)!!.posts.map { it.id })
    }

    @Test
    fun aBodyWhoseEndChangedIsAnotherBody() {
        val start = "あ".repeat(600)
        val before = buildThreadPostListFingerprint(listOf(post("1", start + "safe")))
        val after = buildThreadPostListFingerprint(listOf(post("1", start + "hide")))
        assertNotEquals(before, after)
    }
}
