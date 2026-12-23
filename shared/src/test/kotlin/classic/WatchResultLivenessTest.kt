package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.model.ThreadPresence.ALIVE
import com.valoser.futacha.shared.model.ThreadPresence.GONE
import com.valoser.futacha.shared.model.ThreadPresence.UNKNOWN
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The one check of the kept threads (the patrol's results and the watch-word matches), at each way it can end. On the
 * real clock: the results' own queue has its threads, and a test clock would run the limits out while it works.
 */
class WatchResultLivenessTest {
    private val now = 1_000_000L
    private val preferences = MutableStateFlow<Map<String, String>>(emptyMap())
    @Volatile private var writes = 0
    private val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, args ->
        when (method.name) {
            "getPreferences" -> preferences
            "savePreferences" -> {
                writes++
                @Suppress("UNCHECKED_CAST")
                val values = args[0] as Map<String, String?>
                preferences.value = preferences.value.toMutableMap().apply {
                    values.forEach { (key, value) -> if (value == null) remove(key) else put(key, value) }
                }
            }
            else -> error("Unexpected store call: ${method.name}")
        }
    } as ClassicStore

    private fun watcher() = ClassicWatcherRepository(store, clock = { now })

    private suspend fun ClassicWatcherRepository.keep(count: Int) {
        val _ = recordAll((1..count).map { id ->
            val url = "https://may.2chan.net/b/res/$id.htm"
            // The higher the number, the longer ago it was seen.
            ClassicWatchMatch(ClassicHistoryEntry(url, url, "may-b", "虹裏", "$id", "猫", contentUpdatedAtEpochMillis = now - 100L * id), true, listOf("猫"))
        })
        writes = 0
    }

    private suspend fun ClassicWatcherRepository.live() = load(now).filter { it.active }.map { it.history.threadNo.toInt() }.sorted()
    private val open: suspend (suspend () -> Unit) -> Boolean = { commit -> commit(); true }
    private fun limits(probes: Int = 100, budget: Long = 30_000L, each: Long = 10_000L, shown: Int = 0) = WatchLivenessLimits(probes, budget, each, shown)

    @Test fun onlyAnAnswerOfGoneTakesAThreadOffTheLiveOnes() = runBlocking {
        val watcher = watcher().apply { keep(5) }
        var failures = 0
        val finished = checkWatchResultsAlive(watcher, now, limits(each = 200L), { result ->
            when (result.history.threadNo.toInt()) {
                1 -> GONE
                2 -> ALIVE
                3 -> UNKNOWN
                4 -> throw java.io.IOException("cut off")
                else -> { delay(20_000); GONE } // too late: no answer
            }
        }, open) { failures++ }
        assertEquals(true to 3, finished to failures)
        assertEquals(listOf(2, 3, 4, 5), watcher.live())
        // Only an answer is a check: the three without one keep the time of their last check, and were only tried.
        val rows = watcher.load(now).associateBy { it.history.threadNo.toInt() }
        assertEquals(listOf(true, true, false, false, false), (1..5).map { rows.getValue(it).checkedAtEpochMillis == now })
        assertEquals(listOf(false, false, true, true, true), (1..5).map { rows.getValue(it).triedAtEpochMillis == now })
    }

    /** 100 kept, 20 asked a run, the watch shows the 20 newest: those are all asked in two runs, and no other one is left out. */
    @Test fun theOnesTheWatchShowsAreAskedSoonAndTheRestAreNotStarved() = runBlocking {
        for (answer in listOf(ALIVE, UNKNOWN)) {
            preferences.value = emptyMap()
            val watcher = watcher().apply { keep(100) }
            val asked = mutableListOf<Int>()
            suspend fun run(at: Long) = checkWatchResultsAlive(watcher, at, limits(probes = 20, shown = 20),
                { asked += it.history.threadNo.toInt(); answer }, open) {}
            run(now + 1); run(now + 2)
            assertEquals((1..20).toSet(), asked.filter { it <= 20 }.toSet(), "$answer")
            (3..8).forEach { run(now + it) }
            assertEquals((1..100).toSet(), asked.toSet(), "$answer")
        }
    }

    @Test fun theOnesCheckedLongestAgoAreAskedFirstAndTheRestInTheNextRun() = runBlocking {
        val watcher = watcher().apply { keep(25) }
        val asked = mutableListOf<Int>()
        suspend fun run(at: Long) = checkWatchResultsAlive(watcher, at, limits(probes = 20), { asked += it.history.threadNo.toInt(); ALIVE }, open) {}
        run(now + 1)
        assertEquals((25 downTo 6).toList(), asked)
        assertEquals(2, writes) // in batches, not one write a thread
        asked.clear()
        run(now + 2)
        assertEquals((5 downTo 1).toList(), asked.take(5))
    }

    /** The time runs out, the run is cancelled, the gate refuses, no time was left: what was answered is kept, once. */
    @Test fun aRunCutShortKeepsWhatWasAnsweredAndClaimsNoMore() = runBlocking {
        val watcher = watcher().apply { keep(4) }
        val third = Channel<Unit>(Channel.UNLIMITED)
        val stopsAtThird: suspend (ClassicWatchResult) -> ThreadPresence = {
            if (it.history.threadNo.toInt() > 2) GONE else { third.send(Unit); awaitCancellation() }
        }
        assertEquals(false, checkWatchResultsAlive(watcher, now, limits(budget = 500), stopsAtThird, { false }) {})
        assertEquals(listOf(1, 2, 3, 4), watcher.live())
        assertEquals(false, checkWatchResultsAlive(watcher, now, limits(budget = 0), { throw AssertionError("no time") }, open) {})
        while (third.tryReceive().isSuccess) Unit
        var ended: Throwable? = null
        val run = launch {
            try { val _ = checkWatchResultsAlive(watcher, now, limits(), stopsAtThird, open) {} } catch (cancelled: CancellationException) { ended = cancelled; throw cancelled }
        }
        third.receive()
        assertEquals(0, writes)
        run.cancel(); run.join()
        assertEquals(true, ended != null)
        assertEquals(listOf(1, 2) to 1, watcher.live() to writes)
        assertEquals(false, checkWatchResultsAlive(watcher, now, limits(budget = 500), stopsAtThird, open) {})
        assertEquals(listOf(1, 2), watcher.live())
    }

    @Test fun aRunWithNoTimeLimitGoesThroughThemAll() = runBlocking {
        val watcher = watcher().apply { keep(12) }
        assertEquals(true, checkWatchResultsAlive(watcher, now, limits(budget = Long.MAX_VALUE), { delay(5); GONE }, open) {})
        assertEquals(emptyList(), watcher.live())
    }
}
