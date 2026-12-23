package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** What ふたったー風's thread screen shows after each answer, in every order of them. */
class FtutterThreadShownTest {
    private fun page(name: String) = ThreadPage("1", name, null, null, listOf(Post("1", author = null, subject = null, timestamp = "",
        messageHtml = name, imageUrl = null, thumbnailUrl = null)))

    private enum class Answer { LIVE, SITE_FALLEN, GONE, FAILED, BLANKED, ARCHIVE }

    /** The last answer of the site decides; nothing of an earlier failure stays over a page, and an archive covers no live page. */
    @Test fun everyOrderOfAnswersShowsWhatTheLastOnesSay() {
        fun orders(length: Int): List<List<Answer>> =
            if (length == 0) listOf(emptyList()) else orders(length - 1).flatMap { rest -> Answer.entries.map { rest + it } }
        var tried = 0
        for (opened in listOf(null, page("held"))) for (order in orders(4)) {
            val state = FtutterThreadLoadState(opened, fallenInitial = false, readThroughInitial = 0)
            var live: Boolean? = null
            var shown = opened
            order.forEachIndexed { step, answer ->
                val at = "$order at $step"
                val next = page("$answer$step")
                var taken = answer != Answer.FAILED && answer != Answer.BLANKED
                when (answer) {
                    Answer.LIVE -> { assertTrue(state.showSiteAnswer(next, siteFallen = false), at); live = true; shown = next }
                    Answer.SITE_FALLEN -> { val archived = state.archived; assertEquals(!archived, state.showSiteAnswer(next, siteFallen = true), at)
                        live = false; if (!archived) shown = next }
                    Answer.GONE -> { state.showGone(); live = false }
                    Answer.FAILED -> state.showFailure("x", blank = false)
                    Answer.BLANKED -> state.showFailure("x", blank = true)
                    Answer.ARCHIVE -> { val wanted = live == false || shown == null
                        assertEquals(wanted, state.showArchive(state.page, next), at); if (wanted) shown = next; taken = wanted }
                }
                assertSame(shown, state.page, at)
                if (live != null) assertEquals(live == false, state.fallen, at)
                if (answer == Answer.LIVE) assertFalse(state.archived || state.fallen, at)
                if (taken) {
                    assertNull(state.failedBlank, at); assertNull(state.errorText, at)
                }
                tried++
            }
        }
        assertEquals(2 * 1296 * 4, tried)
    }

    @Test fun anArchiveLaidOverAPageThatChangedMeanwhileIsNotShown() {
        val held = page("held")
        val state = FtutterThreadLoadState(held, fallenInitial = true, readThroughInitial = 0)
        val _ = state.showSiteAnswer(page("newer"), siteFallen = true)
        assertFalse(state.showArchive(held, page("archive")))
        assertTrue(state.wantsArchive())
        assertTrue(state.showArchive(state.page, page("archive")))
    }

    /** Asked once for the opening, again each time the site says it is gone; not again once they answered that they have none. */
    @Test fun archivesThatDidNotAnswerAreAskedAgainAtTheNextRefresh() {
        val state = FtutterThreadLoadState(null, fallenInitial = true, readThroughInitial = 0)
        assertTrue(state.takeArchiveAsk(known = false))
        assertFalse(state.takeArchiveAsk(known = false), "drawn again")
        state.showGone()
        assertTrue(state.takeArchiveAsk(known = false), "refreshed")
        state.showGone()
        assertFalse(state.takeArchiveAsk(known = true), "they said that they have none")
        val _ = state.showSiteAnswer(page("up"), siteFallen = false)
        state.showGone()
        assertTrue(state.takeArchiveAsk(known = true), "it was up in between")
    }
}
