package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.util.StateRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.async

/**
 * The write screen is left only once its text is in the drafts ([futaberLeaveWriteScreen]). Before, 閉じる, another
 * board and the opens over it saved without waiting and closed whatever the answer: a refused or failed save lost the
 * text, and a thread or catalog opened from a link or an AI command opened behind the write screen.
 */
class FutaberLeaveWriteScreenTest {
    private val reply = FutaberPostTarget.Reply("img", "123", "題")
    private val other = FutaberPostTarget.Reply("img", "456", "別")

    private class Screen(startTarget: FutaberPostTarget?, startSubject: String, startComment: String) {
        var target: FutaberPostTarget? = startTarget
        var subject = startSubject
        var comment = startComment
        val targetRef = StateRef({ target }, { target = it })
        val subjectRef = StateRef({ subject }, { subject = it })
        val commentRef = StateRef({ comment }, { comment = it })
        val saves = mutableListOf<Triple<FutaberPostTarget, String, String>>()
        val answers = ArrayDeque<Pair<() -> Unit, () -> Unit>>()
        val afterTurn = ArrayDeque<() -> Unit>()
        val notices = mutableListOf<String>()
        val leaving = FutaberWriteScreenLeaving()
        val outcomes = mutableListOf<Pair<String, FutaberLeave>>()
        val thens: Int get() = outcomes.count { it.second == FutaberLeave.Left }

        fun leave(asker: String = "leave") = leaving.leave(
            targetRef, subjectRef, commentRef,
            saveText = { t, s, c, notSaved, stored -> saves += Triple(t, s, c); answers.addLast(notSaved to stored) },
            afterTurn = { afterTurn.addLast(it) },
            notify = { notices += it },
            answer = { outcomes += asker to it },
        )

        fun stored() = answers.removeFirst().second()
        fun notSaved() = answers.removeFirst().first()
        fun runTurnEnds() { while (afterTurn.isNotEmpty()) afterTurn.removeFirst()() }
    }

    @Test fun itClosesAndGoesOnOnlyAfterTheDraftIsStored() {
        val screen = Screen(reply, "件名", "本文")
        screen.leave()
        assertEquals(listOf(Triple<FutaberPostTarget, String, String>(reply, "件名", "本文")), screen.saves)
        assertEquals("open while the save is unanswered", reply, screen.target)
        assertEquals(0, screen.thens)
        screen.stored()
        // The answer comes inside the store's turn: nothing follows until the turn has ended.
        assertEquals(reply, screen.target)
        assertEquals(0, screen.thens)
        screen.runTurnEnds()
        assertNull(screen.target)
        assertEquals(1, screen.thens)
        assertTrue(screen.notices.isEmpty())
    }

    @Test fun aDraftThatCouldNotBeKeptLeavesTheScreenOpenAndSaysSo() {
        val screen = Screen(reply, "件名", "本文")
        screen.leave()
        screen.notSaved()
        screen.runTurnEnds()
        assertEquals(reply, screen.target)
        assertEquals("本文", screen.comment)
        assertEquals(listOf("leave" to FutaberLeave.Kept), screen.outcomes)
        assertEquals(listOf(FUTABER_WRITE_SCREEN_KEPT_NOTICE), screen.notices)
    }

    @Test fun textTypedWhileTheSaveRanIsSavedTooBeforeItCloses() {
        val screen = Screen(reply, "件名", "本文")
        screen.leave()
        screen.comment = "本文と続き"
        screen.stored()
        screen.runTurnEnds()
        assertEquals(reply, screen.target)
        assertEquals(Triple<FutaberPostTarget, String, String>(reply, "件名", "本文と続き"), screen.saves.last())
        screen.stored()
        screen.runTurnEnds()
        assertNull(screen.target)
        assertEquals(1, screen.thens)
    }

    @Test fun aScreenMovedToAnotherPostMeanwhileIsLeftAsThatMadeIt() {
        for (meanwhile in listOf<FutaberPostTarget?>(null, other)) {
            for (answer in listOf("stored", "not saved")) {
                val screen = Screen(reply, "件名", "本文")
                screen.leave()
                screen.target = meanwhile
                if (answer == "stored") screen.stored() else screen.notSaved()
                screen.runTurnEnds()
                assertEquals("$meanwhile / $answer", meanwhile, screen.target)
                assertEquals("$meanwhile / $answer", listOf("leave" to FutaberLeave.Overtaken), screen.outcomes)
                assertTrue("$meanwhile / $answer", screen.notices.isEmpty())
            }
        }
    }

    /**
     * A way out asked while a leave waits joins it: one save, the same answer for each, in the order asked. Before, an
     * AI reply draft for another thread asked two leaves (the thread, then the draft); the first closed the screen and
     * the second, finding it closed, dropped the draft.
     */
    @Test fun waysOutAskedWhileALeaveWaitsJoinItInOrder() {
        for (ending in listOf("stored", "not saved", "closed meanwhile", "another post meanwhile")) {
            for (askers in 1..3) {
                val case = "$ending / $askers"
                val screen = Screen(reply, "件名", "本文")
                val names = (1..askers).map { "way $it" }
                names.forEach { screen.leave(it) }
                assertEquals(case, 1, screen.saves.size)
                assertTrue(case, screen.outcomes.isEmpty())
                when (ending) {
                    "closed meanwhile" -> { screen.target = null; screen.stored() }
                    "another post meanwhile" -> { screen.target = other; screen.stored() }
                    "stored" -> screen.stored()
                    else -> screen.notSaved()
                }
                screen.runTurnEnds()
                val expected = when (ending) {
                    "stored" -> FutaberLeave.Left
                    "not saved" -> FutaberLeave.Kept
                    else -> FutaberLeave.Overtaken
                }
                assertEquals(case, names.map { it to expected }, screen.outcomes)
                assertEquals(case, if (ending == "not saved") listOf(FUTABER_WRITE_SCREEN_KEPT_NOTICE) else emptyList(), screen.notices)
                // A way out asked after the answer is a leave of its own.
                screen.target = reply
                screen.leave("later")
                assertEquals(case, 2, screen.saves.size)
            }
        }
    }

    /** The command's next step and its done message wait for the move: an answer that comes later is waited for. */
    @Test fun aCommandWaitsForItsMoveAndTellsItsMessageOnlyWhenItMoved() = kotlinx.coroutines.runBlocking {
        for (answer in FutaberMove.entries) {
            var reply: ((FutaberMove) -> Unit)? = null
            val waiting = async(kotlinx.coroutines.Dispatchers.Unconfined) { futaberAwaitMove { reply = it } }
            kotlinx.coroutines.yield()
            assertTrue("$answer: still waiting", waiting.isActive)
            reply!!(answer)
            assertEquals(answer, kotlinx.coroutines.withTimeout(5_000) { waiting.await() })
        }
        assertEquals("開きました", futaberAiMessageAfterMove(FutaberMove.Moved, "開きました"))
        assertNull(futaberAiMessageAfterMove(FutaberMove.WriteScreenKept, "開きました"))
        assertNull(futaberAiMessageAfterMove(FutaberMove.Refused, "開きました"))
        assertEquals(FUTABER_AI_MOVE_OVERTAKEN_NOTICE, futaberAiMessageAfterMove(FutaberMove.Overtaken, "開きました"))
    }

    @Test fun withNoWriteScreenItGoesOnAtOnceAndSavesNothing() {
        val screen = Screen(null, "", "")
        screen.leave()
        assertEquals(1, screen.thens)
        assertTrue(screen.saves.isEmpty())
    }

    /** The answer the leave waits for comes for every outcome of the drafts' write, unchanged included. */
    @Test fun theDraftsWriteAnswersStoredAlsoWhenNothingChanged() {
        val boards = listOf(BoardSummary("img", "虹裏", "", "https://img.2chan.net/b/", ""))
        val stored = encodeFutaberDrafts(futaberDraftsWithText(emptyList(), reply, boards, "件名", "本文", 1L))
        var storedAnswers = 0
        var notSavedAnswers = 0
        // Unchanged: nothing written, and still stored.
        futaberEditDrafts({ _, change, _, _ -> change(stored) }, {}, { notSavedAnswers++ }, { storedAnswers++ }) {
            futaberDraftsWithText(it, reply, boards, "件名", "本文", 2L)
        }
        assertEquals(1, storedAnswers)
        // Changed and written.
        futaberEditDrafts({ _, change, afterSaved, _ -> change(stored)?.let { afterSaved() } }, {}, { notSavedAnswers++ }, { storedAnswers++ }) {
            futaberDraftsWithText(it, reply, boards, "件名", "別の本文", 2L)
        }
        assertEquals(2, storedAnswers)
        // Changed and not written: not stored.
        futaberEditDrafts({ _, change, _, afterNotSaved -> change(stored); afterNotSaved() }, {}, { notSavedAnswers++ }, { storedAnswers++ }) {
            futaberDraftsWithText(it, reply, boards, "件名", "別の本文", 2L)
        }
        assertEquals(2, storedAnswers)
        assertEquals(1, notSavedAnswers)
    }

    @Test fun anAiDraftKeepsASubjectTypedAlready() {
        assertEquals("打った件名", futaberSubjectWithAiDraft(typed = "打った件名", offered = "AIの件名"))
        assertEquals("AIの件名", futaberSubjectWithAiDraft(typed = "", offered = "AIの件名"))
        assertEquals("AIの件名", futaberSubjectWithAiDraft(typed = "  ", offered = "AIの件名"))
        assertEquals("打った件名", futaberSubjectWithAiDraft(typed = "打った件名", offered = ""))
        assertEquals("同じ", futaberSubjectWithAiDraft(typed = "同じ", offered = "同じ"))
    }
}
