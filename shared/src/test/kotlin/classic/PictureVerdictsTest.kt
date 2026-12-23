package com.valoser.futacha.shared.classic

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/** "Not looked at yet" is never "allowed": what goes out of the app waits for the answer or goes without the post. */
class PictureVerdictsTest {
    private val rule = ClassicNgRule("r", ClassicNgKind.THREAD_IMAGE_PHASH, "*", "0000000000000000", 0L)
    private val posts = listOf("1", "2", "3")
    private val now = PictureNgInput(posts, listOf(rule), 8)
    private fun answers(hidden: Set<String> = emptySet(), undecided: Set<String> = emptySet(), ended: Boolean, input: PictureNgInput = now) =
        PictureVerdicts(input, hidden, undecided, ended)

    @Test fun thePostsOfAnotherListRulesOrThresholdAreNotDecided() {
        val made = answers(ended = true)
        assertEquals(true, made.mayLeaveTheScreen("1", now))
        val others = listOf(
            PictureNgInput(posts.toMutableList(), listOf(rule), 8), // an equal list is another one
            PictureNgInput(posts, listOf(rule, rule.copy(id = "r2")), 8),
            PictureNgInput(posts, listOf(rule), 9)
        )
        for (other in others) {
            assertNull(made.mayLeaveTheScreen("1", other))
            assertNull(WithheldPosts.from(emptySet(), made, other, chain = false))
            assertNull(WithheldPosts.fromFinished(emptySet(), made, other))
        }
        assertNull(null.mayLeaveTheScreen("1", now))
        assertNull(WithheldPosts.from(emptySet(), null, now, chain = false))
        // With no picture rule there is nothing to wait for.
        assertEquals(true, null.mayLeaveTheScreen("1", PictureNgInput(posts, emptyList(), 8)))
    }

    @Test fun whatIsWithheldIsHiddenOrNotDecided() {
        val going = answers(hidden = setOf("2"), undecided = setOf("3"), ended = false)
        assertEquals(listOf(true, false, null), posts.map { going.mayLeaveTheScreen(it, now) })
        assertEquals(setOf("1", "2", "3"), WithheldPosts.from(setOf("1"), going, now, chain = false)?.ids)
        // A reply to a post still being judged may turn out hidden with it.
        assertNull(WithheldPosts.from(setOf("1"), going, now, chain = true))
        assertNull(WithheldPosts.fromFinished(setOf("1"), going, now), "a summary waits for every picture")
        val ended = answers(hidden = setOf("2"), undecided = setOf("3"), ended = true)
        assertEquals(listOf(true, false, false), posts.map { ended.mayLeaveTheScreen(it, now) })
        assertEquals(setOf("2", "3"), WithheldPosts.fromFinished(emptySet(), ended, now)?.ids)
        assertEquals(setOf("2", "3"), WithheldPosts.from(emptySet(), ended, now, chain = true)?.ids)
        assertEquals(WithheldFromAi(null, null), WithheldFromAi.of(null, ended, now, chain = false), "the rules have not looked yet")
    }

    @Test fun anAnswerThatComesLateIsWaitedForAndTheRulesOfThatMomentCount() = runBlocking {
        for ((late, expected) in listOf(answers(ended = true) to true, answers(hidden = setOf("1"), ended = true) to false,
            answers(undecided = setOf("1"), ended = true) to false)) {
            var held by mutableStateOf<PictureVerdicts?>(answers(undecided = setOf("1"), ended = false))
            var asked by mutableStateOf(now)
            val waiting = async { awaitMayLeaveTheScreen("1", { held }, { asked }) }
            repeat(20) { yield() }
            assertTrue(waiting.isActive)
            // A rule was added meanwhile: the answers for the earlier rules do not count.
            asked = PictureNgInput(posts, listOf(rule, rule.copy(id = "new")), 8)
            held = answers(ended = true)
            Snapshot.sendApplyNotifications()
            repeat(20) { yield() }
            assertTrue(waiting.isActive, "answers for earlier rules")
            held = answers(late.hidden, late.undecided, late.ended, asked)
            Snapshot.sendApplyNotifications()
            assertEquals(expected, withTimeout(5_000) { waiting.await() })
        }
    }
}
