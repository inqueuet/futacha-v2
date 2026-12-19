package com.valoser.futacha.shared.watch

import kotlin.test.Test
import kotlin.test.assertEquals

/** Every thread of a snapshot keeps its count; those it left out keep theirs, the most recently seen first, up to the cap. */
class WatchKeptCountsTest {
    @Test fun absentThreadsKeepTheirCountsUpToTheCapNewestFirst() {
        for (max in listOf(1, 3, 5, 8)) for (absentCount in 0..6) for (currentCount in 0..4) {
            val previous = (0 until absentCount).associate { "old$it" to it } // old0 seen longest ago
            val current = (0 until currentCount).associate { "now$it" to 100 + it }
            val kept = keepCountsOfAbsentThreads(previous, current, max)
            val room = (max - currentCount).coerceAtLeast(0)
            val expectedAbsent = (0 until absentCount).toList().takeLast(room).map { "old$it" }
            assertEquals(expectedAbsent + current.keys, kept.keys.toList(), "max $max absent $absentCount current $currentCount")
            current.forEach { (key, value) -> assertEquals(value, kept[key]) }
        }
    }

    @Test fun aThreadSeenAgainTakesItsNewCountAndBecomesTheNewest() {
        val kept = keepCountsOfAbsentThreads(mapOf("a" to 1, "b" to 2), mapOf("a" to 5), max = 3)
        assertEquals(listOf("b", "a"), kept.keys.toList())
        assertEquals(5, kept["a"])
    }
}
