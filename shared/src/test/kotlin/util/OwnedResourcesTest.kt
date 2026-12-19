package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Whatever step of the making fails, and whichever closes fail, everything made is closed once, latest first.
 */
class OwnedResourcesTest {
    private class Made(val name: String, private val log: MutableList<String>, private val failsToClose: Boolean = false) {
        fun close() {
            log += "close $name"
            if (failsToClose) throw IllegalStateException("close $name")
        }
    }

    /** Makes a, b, c, d in order, failing right after [failAfter] were made (or never, when it is past the end). */
    private fun make(log: MutableList<String>, failAfter: Int, failingCloses: Set<String> = emptySet()) =
        OwnedResources.open {
            listOf("a", "b", "c", "d").forEachIndexed { i, name ->
                if (i == failAfter) throw IllegalArgumentException("making $name")
                own(Made(name, log, name in failingCloses)) { it.close() }
            }
            "made"
        }

    @Test fun aFailureAtEveryStepClosesWhatWasMadeLatestFirst() {
        for (failAfter in 0..3) {
            val log = mutableListOf<String>()
            val failure = assertFailsWith<IllegalArgumentException> { make(log, failAfter) }
            assertEquals("making ${"abcd"[failAfter]}", failure.message)
            assertEquals((failAfter - 1 downTo 0).map { "close ${"abcd"[it]}" }, log, "failing after $failAfter")
        }
    }

    @Test fun everyCloseIsTriedWhicheverFailAndTheFirstFailureGoesOn() {
        val names = listOf("a", "b", "c", "d")
        for (mask in 0 until (1 shl names.size)) {
            val failing = names.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            val log = mutableListOf<String>()
            val opened = make(log, failAfter = 99, failingCloses = failing)
            val thrown = runCatching { opened.resources.close() }.exceptionOrNull()
            assertEquals(listOf("close d", "close c", "close b", "close a"), log, "failing $failing")
            if (failing.isEmpty()) {
                assertEquals(null, thrown)
            } else {
                val latestFailing = names.last { it in failing }
                assertEquals("close $latestFailing", thrown?.message, "the first close to fail")
                assertEquals(failing.size - 1, thrown!!.suppressed.size, "the others are kept with it")
            }
            // A second close does nothing.
            opened.resources.close()
            assertEquals(4, log.size)
        }
    }

    @Test fun aFailureWhileMakingAndOneWhileClosingAreBothKept() {
        val log = mutableListOf<String>()
        val failure = assertFailsWith<IllegalArgumentException> { make(log, failAfter = 2, failingCloses = setOf("a")) }
        assertEquals(listOf("close b", "close a"), log)
        assertEquals("close a", failure.suppressed.single().message)
    }

    @Test fun nothingCanBeOwnedOnceClosed() {
        val log = mutableListOf<String>()
        val opened = make(log, failAfter = 99)
        opened.resources.close()
        val late = Made("late", log)
        assertFailsWith<IllegalStateException> { opened.resources.own(late) { it.close() } }
        assertEquals("close late", log.last(), "what a late step made is closed at once")
    }

    @Test fun whatIsMadeIsHandedBackWithItsResources() {
        val log = mutableListOf<String>()
        val opened = make(log, failAfter = 99)
        assertSame("made", opened.value)
        assertTrue(log.isEmpty())
    }
}
