package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.ThreadPresence
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Only a thread a probe found gone is recorded as deleted: every answer (alive, gone, unknown) at every position, the
 * probe cap (64) just below, at and past, and a time limit hit before, at and after each answer.
 */
class CatalogDroppedProbeTest {
    private fun item(n: Int) = CatalogItem("$n", "https://may.2chan.net/b/res/$n.htm", null, null, null, replyCount = 0)
    private val answers = listOf(ThreadPresence.ALIVE, ThreadPresence.GONE, ThreadPresence.UNKNOWN)

    /** Item n answers answers[(n + shift) % 3]. */
    private fun answer(n: Int, shift: Int) = answers[(n + shift) % answers.size]

    @Test fun onlyWhatAProbeFoundGoneWithinTheCapIsGone() = runBlocking {
        for (count in listOf(63, 64, 65, 70)) {
            for (shift in answers.indices) {
                val vanished = (1..count).map(::item)
                val probed = mutableListOf<Int>()
                val gone = probeVanishedThreadsGone(vanished, maxProbes = 64, totalTimeoutMillis = 5_000) {
                    probed += it.id.toInt()
                    answer(it.id.toInt(), shift)
                }
                val expected = (1..minOf(count, 64)).filter { answer(it, shift) == ThreadPresence.GONE }.map { "$it" }.toSet()
                assertEquals(expected, gone, "$count vanished, shift $shift")
                assertEquals((1..minOf(count, 64)).toList(), probed, "$count vanished: at most 64 probed, in order")
            }
        }
    }

    @Test fun aProbeCutByTheTimeLimitCountsOnlyWhatItFoundBefore() = runBlocking {
        for (hangsAt in 1..6) {
            val vanished = (1..6).map(::item)
            val gone = probeVanishedThreadsGone(vanished, maxProbes = 64, totalTimeoutMillis = 200) {
                val n = it.id.toInt()
                if (n == hangsAt) awaitCancellation()
                answer(n, 0)
            }
            val expected = (1 until hangsAt).filter { answer(it, 0) == ThreadPresence.GONE }.map { "$it" }.toSet()
            assertEquals(expected, gone, "hangs at $hangsAt")
        }
    }

    @Test fun nothingProbedIsNothingGone() = runBlocking {
        assertEquals(emptySet(), probeVanishedThreadsGone((1..5).map(::item), maxProbes = 0, totalTimeoutMillis = 5_000) { ThreadPresence.GONE })
        assertEquals(emptySet(), probeVanishedThreadsGone(emptyList(), maxProbes = 64, totalTimeoutMillis = 5_000) { ThreadPresence.GONE })
    }
}
