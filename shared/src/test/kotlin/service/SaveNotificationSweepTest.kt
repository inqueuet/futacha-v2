package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.notification.FakeNotificationSystem
import com.valoser.futacha.shared.notification.FakeNotificationSystem.Answer
import com.valoser.futacha.shared.notification.NotificationPost
import com.valoser.futacha.shared.testing.changeAndChangeBack
import com.valoser.futacha.shared.testing.timesAround
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every combination of how the save notification began, how the app lock changes (in order and in time: each change back
 * on every side of the progress interval and the settle time), how the system answers the posts, and how the progress
 * moves, in virtual time. The system is FakeNotificationSystem, which makes each of Android's answers:
 * it shows a post, refuses it, takes it without an error and drops it (an app that updates too fast), or shows it late.
 * What the save promises the person, checked against what the system shows (not what the collector believes):
 *
 * - once the system shows posts again, it shows what the lock asks now (no title under the lock, the title back after);
 * - a post the system takes was asked for by the lock as it is at that moment (an older request never lands later);
 * - while the system refuses or drops, the collector keeps trying, no faster than its back-off, and never stops early;
 * - the system is never asked more often than the progress interval, the settle time and the back-off allow.
 *
 * Each way of answering is counted: one that refuses, drops or delays but was never made to fails the sweep.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SaveNotificationSweepTest {
    private val id = 4101

    /** How the save began: what the foreground notification was asked to show, how the system took it, what it showed before. */
    private class Start(val name: String, val asked: Boolean, val answer: Answer?, val before: Boolean?)

    private val starts = listOf(
        Start("the title shown", false, Answer.SHOW, null),
        Start("the hidden form shown", true, Answer.SHOW, null),
        Start("the hide dropped, the title still shown", true, Answer.DROP, false),
        Start("the hide late, the title shown until then", true, Answer.LATE, false),
        Start("not known, the title shown", false, null, false),
    )

    private class LockScript(val name: String, val initial: Boolean, val changes: List<Pair<Long, Boolean>>)

    private val scripts = listOf(
        LockScript("never locked", false, emptyList()),
        LockScript("locked throughout", true, emptyList()),
        LockScript("locked at the start", false, listOf(0L to true)),
        LockScript("locked inside the interval", false, listOf(300L to true)),
        LockScript("locked after a while", false, listOf(1_500L to true)),
        LockScript("unlocked inside the interval", true, listOf(300L to false)),
        LockScript("locked then unlocked", false, listOf(300L to true, 2_000L to false)),
        LockScript("unlocked then locked", true, listOf(300L to false, 2_000L to true)),
        LockScript("toggled quickly", false, listOf(300L to true, 310L to false, 320L to true)),
    ) + changedBack(initial = true, "unlocked") + changedBack(initial = false, "locked")

    /**
     * The lock changed and changed back on every side of the limits: the first change around the start's settle time
     * (when the start is first seen) and well after it, the change back around the progress interval and the settle
     * time after it. A lock set again 200 ms after an unlock, while the unlock's post was not seen yet, left the title
     * shown with the progress standing still.
     */
    private fun changedBack(initial: Boolean, first: String): List<LockScript> =
        changeAndChangeBack(
            timesAround(SAVE_NOTIFICATION_SETTLE_MS) + 1_500L,
            SAVE_PROGRESS_NOTIFICATION_INTERVAL_MS, SAVE_NOTIFICATION_SETTLE_MS,
        ).map { (at, back) -> LockScript("$first at $at and back at $back", initial, listOf(at to !initial, back to initial)) }

    /** How the system answers each post: by its number, what it hides and the time; [faults] it is meant to make. */
    private class Answers(val name: String, val faults: Set<Answer>, val answer: (call: Int, hidden: Boolean, now: Long) -> Answer)

    private val answers = listOf(
        Answers("shows every post", emptySet()) { _, _, _ -> Answer.SHOW },
        Answers("refuses the first post", setOf(Answer.REFUSE)) { call, _, _ -> if (call == 0) Answer.REFUSE else Answer.SHOW },
        Answers("refuses the first three", setOf(Answer.REFUSE)) { call, _, _ -> if (call < 3) Answer.REFUSE else Answer.SHOW },
        Answers("refuses everything for ten seconds", setOf(Answer.REFUSE)) { _, _, now -> if (now < 10_000L) Answer.REFUSE else Answer.SHOW },
        Answers("refuses everything", setOf(Answer.REFUSE)) { _, _, _ -> Answer.REFUSE },
        Answers("drops the first post", setOf(Answer.DROP)) { call, _, _ -> if (call == 0) Answer.DROP else Answer.SHOW },
        Answers("drops every hide for ten seconds", setOf(Answer.DROP)) { _, h, now -> if (h && now < 10_000L) Answer.DROP else Answer.SHOW },
        Answers("drops every other post", setOf(Answer.DROP)) { call, _, _ -> if (call % 2 == 0) Answer.DROP else Answer.SHOW },
        Answers("drops everything", setOf(Answer.DROP)) { _, _, _ -> Answer.DROP },
        Answers("shows every post late", setOf(Answer.LATE)) { _, _, _ -> Answer.LATE },
        Answers("refuses, drops and delays in turn", setOf(Answer.REFUSE, Answer.DROP, Answer.LATE)) { call, _, _ ->
            listOf(Answer.REFUSE, Answer.DROP, Answer.LATE, Answer.SHOW)[call % 4]
        },
    )

    /**
     * How the progress moves. [MovingThroughout] ticks every 100 ms to the end, faster than the settle time: each tick
     * cancelled the settle wait and the retries before, so a dropped hide was never made again while the save went on.
     */
    private enum class Progress { None, Still, Moving, MovingThenDone, MovingThroughout }

    private val endMillis = 60_000L

    @Test
    fun everyCombinationShowsWhatTheLockAsksOnceTheSystemShowsPosts() = runTest {
        val faultsPerAnswer = answers.associate { it.name to mutableMapOf<Answer, Int>() }
        var combinations = 0
        for (start in starts) for (script in scripts) for (answer in answers) for (progressShape in Progress.entries) {
            val name = "start ${start.name}, ${script.name}, ${answer.name}, progress $progressShape"
            val result = runOne(start, script, answer, progressShape)
            combinations++
            for (fault in answer.faults) {
                faultsPerAnswer.getValue(answer.name).merge(fault, result.system.count(fault), Int::plus)
            }
            val finalHidden = script.changes.lastOrNull()?.second ?: script.initial
            for ((at, asked, current) in result.taken) {
                // A change at the very instant of a post cannot be read before it (the next post follows it).
                if (script.changes.any { it.first == at }) continue
                assertEquals(current, asked, "$name: a post taken at $at shows a request the lock no longer asks")
            }
            val startShows = result.startShows
            if (answer.name == "refuses everything" || answer.name == "drops everything") {
                assertEquals(startShows, result.system.shown[id], "$name: the system shows a post it never showed")
                if (startShows != finalHidden) {
                    assertTrue(result.callsAfter(30_000L) >= 1, "$name: the collector stopped trying")
                }
            } else {
                assertEquals(finalHidden, result.system.shown[id], "$name: the system shows other than the lock asks")
            }
            // Progress moving to the end goes on being shown once the system shows posts (it stood still at the start's
            // value while each tick cancelled the wait to see the start).
            if (progressShape == Progress.MovingThroughout && answer.name == "shows every post") {
                assertTrue(result.callsAfter(endMillis - 5_000L) >= 1, "$name: the progress is no longer posted")
            }
            // The back-off (from 1 s, at most 30 s), the settle time and the 700 ms progress interval bound the posts.
            assertTrue(result.calls.size <= endMillis / 700 + 40, "$name: ${result.calls.size} posts in $endMillis ms")
        }
        assertEquals(starts.size * scripts.size * answers.size * Progress.entries.size, combinations)
        for (answer in answers) for (fault in answer.faults) {
            assertTrue(faultsPerAnswer.getValue(answer.name).getValue(fault) > 0, "${answer.name} was never made to $fault")
        }
    }

    private class Run(
        val calls: List<Long>,
        val taken: List<Triple<Long, Boolean, Boolean>>,
        val system: FakeNotificationSystem<Boolean>,
        val startShows: Boolean?,
    ) {
        fun callsAfter(millis: Long) = calls.count { it >= millis }
    }

    private suspend fun TestScope.runOne(start: Start, script: LockScript, answer: Answers, shape: Progress): Run {
        val progress = MutableStateFlow(if (shape == Progress.None) null else "0%")
        val hidden = MutableStateFlow(script.initial)
        val calls = mutableListOf<Long>()
        val taken = mutableListOf<Triple<Long, Boolean, Boolean>>()
        val startedAt = testScheduler.currentTime
        fun now() = testScheduler.currentTime - startedAt
        val system = FakeNotificationSystem<Boolean>()
        start.before?.let { system.showUnmarked(id, it) }
        val startPost = start.answer?.let { way ->
            system.answers += way
            system.notifications.post(id, start.asked) as NotificationPost.Accepted
        }
        system.asked.clear()
        // A late start is applied after 400 ms, before the settle time ends; the later late posts every 400 ms.
        val startShows = if (start.answer == Answer.SHOW || start.answer == Answer.LATE) start.asked else start.before
        system.decide = { h ->
            val call = calls.size - 1
            answer.answer(call, h, now()).also { if (it == Answer.SHOW || it == Answer.DROP || it == Answer.LATE) taken += Triple(now(), h, hidden.value) }
        }
        var lastAt = 0L
        val collector = launch {
            collectSaveProgressNotifications(
                progress = progress, hidden = hidden, start = SaveNotificationAsked(start.asked, startPost),
                nowMillis = { now() + 10_000L }, lastPostedAt = { lastAt }, markPosted = { lastAt = it },
                seen = { system.notifications.seen(id, it) },
            ) { _, h ->
                calls += now()
                system.notifications.post(id, h)
            }
        }
        val applier = launch { while (true) { delay(400); system.applyLate() } }
        val lock = launch {
            var at = 0L
            for ((change, value) in script.changes) {
                delay(change - at)
                at = change
                hidden.value = value
            }
        }
        val mover = launch {
            if (shape == Progress.MovingThroughout) {
                var step = 0
                while (true) {
                    delay(100)
                    progress.value = "${++step}"
                }
            }
            if (shape == Progress.Moving || shape == Progress.MovingThenDone) {
                for (step in 1..100) {
                    delay(100)
                    progress.value = "$step%"
                    if (shape == Progress.MovingThenDone && step == 10) {
                        progress.value = null
                        break
                    }
                }
            }
        }
        advanceTimeBy(endMillis)
        runCurrent()
        collector.cancel()
        applier.cancel()
        lock.cancel()
        mover.cancel()
        system.applyLate()
        return Run(calls, taken, system, startShows)
    }
}
