package com.valoser.futacha.wear.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Watching the phone while the screen is on, across screen stops and starts: answers of an ended run, of an earlier
 * notice and of an earlier registration change nothing; a pending registration is not tried again.
 */
class PhoneWatchRunsTest {
    @Test fun anAnswerOfARunThatEndedChangesNothingAfterTheScreenCameBack() {
        val runs = PhoneWatchRuns()
        val first = runs.start()
        val slowNotice = runs.beginNotice(first)!!
        runs.stop(first)
        val second = runs.start()
        // The old run's slow connected-nodes answer, and a late listener call of it.
        assertFalse(runs.isCurrentNotice(first, slowNotice))
        assertNull(runs.beginNotice(first))
        // The new run's notices count.
        val notice = runs.beginNotice(second)!!
        assertTrue(runs.isCurrentNotice(second, notice))
        // A notice number from before the restart, even the latest one then, is not current in the new run.
        assertFalse(runs.isCurrentNotice(second, slowNotice))
    }

    /** A start before the earlier run's stop (two screen starts overlapping): the earlier run's notices are not current. */
    @Test fun aNewRunEndsTheNoticesOfTheOneBeforeAlsoBeforeItsStop() {
        val runs = PhoneWatchRuns()
        val first = runs.start()
        val lookup = runs.subscribe(first)!!
        val notice = runs.beginNotice(first)!!
        val second = runs.start()
        assertFalse(runs.isCurrentNotice(second, notice))
        assertFalse(runs.takesFirstLookup(lookup))
        assertFalse(runs.isCurrentNotice(first, notice))
    }

    @Test fun anEndedRunStopsAlsoWithoutANewOne() {
        val runs = PhoneWatchRuns()
        val run = runs.start()
        val notice = runs.beginNotice(run)!!
        runs.stop(run)
        assertFalse(runs.isCurrentNotice(run, notice))
        assertNull(runs.subscribe(run))
        assertFalse(runs.resubscribeDue(run))
    }

    @Test fun aLateStopOfAnEarlierRunDoesNotEndTheNewOne() {
        val runs = PhoneWatchRuns()
        val first = runs.start()
        val second = runs.start()
        runs.stop(first)
        assertTrue(runs.isLive(second))
    }

    @Test fun aPendingRegistrationIsNotTriedAgain() {
        val runs = PhoneWatchRuns()
        val run = runs.start()
        runs.subscribe(run)
        repeat(5) { assertFalse("no answer yet is not a failure", runs.resubscribeDue(run)) }
        assertNull(runs.listenerRegistered)
    }

    @Test fun aLateAnswerOfAnEarlierRegistrationCountsForNothing() {
        val runs = PhoneWatchRuns()
        val run = runs.start()
        val first = runs.subscribe(run)!!
        runs.registered(first, works = false)
        assertTrue(runs.resubscribeDue(run))
        runs.resubscribing()
        val second = runs.subscribe(run)!!
        // The first one's lookup failing late does not make the second one due again.
        assertFalse(runs.firstLookupFailed(first))
        runs.registered(first, works = false)
        assertFalse(runs.resubscribeDue(run))
        runs.registered(second, works = true)
        assertFalse(runs.resubscribeDue(run))
        assertEquals(true, runs.listenerRegistered)
    }

    @Test fun aFailingRegistrationIsTriedAgainAFewTimesPerRun() {
        val runs = PhoneWatchRuns()
        val run = runs.start()
        var tries = 0
        assertTrue(runs.firstLookupFailed(runs.subscribe(run)!!))
        while (runs.resubscribeDue(run)) {
            runs.resubscribing()
            tries++
            runs.registered(runs.subscribe(run)!!, works = false)
        }
        assertEquals(PhoneWatchRuns.MAX_ATTEMPTS, tries)
        // The screen coming back starts the tries again.
        runs.stop(run)
        val next = runs.start()
        runs.registered(runs.subscribe(next)!!, works = false)
        assertTrue(runs.resubscribeDue(next))
    }

    @Test fun theRuleOfTryingAgain() {
        assertTrue(PhoneWatchRuns.shouldResubscribe(listenerRegistered = false, firstLookupFailed = false, attempts = 0))
        assertTrue(PhoneWatchRuns.shouldResubscribe(listenerRegistered = true, firstLookupFailed = true, attempts = 2))
        assertFalse(PhoneWatchRuns.shouldResubscribe(listenerRegistered = false, firstLookupFailed = true, attempts = PhoneWatchRuns.MAX_ATTEMPTS))
        assertFalse(PhoneWatchRuns.shouldResubscribe(listenerRegistered = true, firstLookupFailed = false, attempts = 0))
        assertFalse(PhoneWatchRuns.shouldResubscribe(listenerRegistered = null, firstLookupFailed = false, attempts = 0))
    }

    /**
     * Every order of the first lookups' answers with a registration again and a notice: a lookup is taken only while its
     * run, its registration and its notice are all current, success and failure alike, and a failure not taken leaves
     * nothing due.
     */
    @Test fun aFirstLookupIsTakenOnlyWithItsRunRegistrationAndNoticeCurrent() {
        data class Step(val name: String, val act: (PhoneWatchRuns, Long, MutableMap<String, PhoneWatchRuns.Subscription>) -> Unit)
        val steps = listOf(
            Step("second registration") { runs, run, subs -> runs.subscribe(run)?.let { subs["second"] = it } },
            Step("notice") { runs, run, _ -> runs.beginNotice(run) },
            Step("screen stopped") { runs, run, _ -> runs.stop(run) },
        )
        var cases = 0
        for (failing in listOf(false, true)) for (count in 0..steps.size) for (chosen in steps.indices.toList().orders(count)) {
            val runs = PhoneWatchRuns()
            val run = runs.start()
            val subs = mutableMapOf("first" to runs.subscribe(run)!!)
            runs.registered(subs.getValue("first"), works = false)
            chosen.forEach { steps[it].act(runs, run, subs) }
            val names = chosen.map { steps[it].name }
            val expected = names.isEmpty()
            val first = subs.getValue("first")
            val taken = if (failing) runs.firstLookupFailed(first) else runs.takesFirstLookup(first)
            assertEquals("$names failing=$failing", expected, taken)
            if (failing && !expected) assertFalse("$names: a failure not taken is not a reason to register again", runs.firstLookupFailed)
            subs["second"]?.let { second ->
                val live = "screen stopped" !in names
                val noticeAfter = names.indexOf("notice") > names.indexOf("second registration")
                assertEquals("$names: the second lookup", live && !noticeAfter, runs.takesFirstLookup(second))
            }
            cases++
        }
        assertEquals(32, cases)
    }

    /** Every ordered choice of [count] of the items. */
    private fun List<Int>.orders(count: Int): List<List<Int>> =
        if (count == 0) listOf(emptyList()) else flatMap { first -> (this - first).orders(count - 1).map { listOf(first) + it } }
}
