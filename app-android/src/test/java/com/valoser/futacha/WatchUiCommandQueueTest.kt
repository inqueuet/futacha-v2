package com.valoser.futacha

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C4-1: a watch command reaches the app only while a MainActivity is started.
 * The app's collector also runs in the background, so a command handed over at
 * once opened the thread there and started reading when the app was opened,
 * however much later.
 */
class WatchUiCommandQueueTest {
    private val open = FutachaAiCommand(FutachaAiAction.OpenThread, mapOf("threadId" to "1"), "wear-os")
    private val read = FutachaAiCommand(FutachaAiAction.StartThreadReadAloud, mapOf("threadId" to "1"), "wear-os")

    private fun elapsed(): Long = System.nanoTime() / 1_000_000L

    @Test
    fun commandIsHandedOverAtOnceWhileAnActivityIsStarted() = runBlocking {
        val bridge = mutableListOf<Pair<FutachaAiCommand, Long>>()
        val queue = WatchUiCommandQueue(this, MutableStateFlow(1), { c, age -> bridge += c to age; true }, ::elapsed, maxAgeMillis = 60_000L, warn = {})
        assertTrue(queue.submit(open))
        assertEquals(listOf(open to 60_000L), bridge)
    }

    @Test
    fun commandsWaitInOrderUntilAnActivityStarts() = runBlocking {
        val started = MutableStateFlow(0)
        val bridge = mutableListOf<FutachaAiCommand>()
        val queue = WatchUiCommandQueue(this, started, { c, _ -> bridge += c; true }, ::elapsed, maxAgeMillis = 60_000L, warn = {})
        queue.submit(open)
        queue.submit(read)
        delay(50)
        assertTrue("handed over while no activity is started", bridge.isEmpty())
        started.value = 1
        withTimeout(5_000L) { while (bridge.size < 2) delay(10) }
        assertEquals(listOf(open, read), bridge)
    }

    @Test
    fun commandIsDroppedWhenNoActivityStartsInTime() = runBlocking {
        val started = MutableStateFlow(0)
        val bridge = mutableListOf<FutachaAiCommand>()
        val queue = WatchUiCommandQueue(this, started, { c, _ -> bridge += c; true }, ::elapsed, maxAgeMillis = 100L, warn = {})
        queue.submit(read)
        delay(400)
        started.value = 1
        delay(100)
        assertTrue("an expired command reached the app", bridge.isEmpty())
        // A later command is handed over normally.
        assertTrue(queue.submit(open))
        assertEquals(listOf(open), bridge)
    }

    @Test
    fun theWatchIsToldWhenACommandIsDropped() = runBlocking {
        val told = mutableListOf<Set<String?>>()
        val queue = WatchUiCommandQueue(this, MutableStateFlow(0), { _, _ -> true }, ::elapsed, maxAgeMillis = 100L, warn = {}, onExpired = { told += it })
        queue.submit(read)
        delay(400)
        assertEquals(listOf(setOf<String?>(null)), told)
    }

    // Audit 11: every reachable v2 watch was told, also one that sent nothing.
    @Test
    fun onlyTheWatchThatSentTheDroppedCommandIsTold() = runBlocking {
        val told = mutableListOf<Set<String?>>()
        val queue = WatchUiCommandQueue(this, MutableStateFlow(0), { _, _ -> true }, ::elapsed, maxAgeMillis = 100L, warn = {}, onExpired = { told += it })
        queue.submit(read, sourceNodeId = "watch-a")
        delay(400)
        assertEquals(listOf(setOf<String?>("watch-a")), told)
        assertEquals(listOf("watch-a"), watchDroppedCommandTargetIds(told.single()) { listOf("watch-a", "watch-b") })
        // A sender that is not known still reaches every watch, as before.
        assertEquals(listOf("watch-a", "watch-b"), watchDroppedCommandTargetIds(setOf(null)) { listOf("watch-a", "watch-b") })
    }

    // Phase 11 audit: the sender was told only if a capability lookup listed it; a lookup that timed out, or a watch
    // whose capability had not reached the phone yet, left it showing "要求しました" for good.
    @Test
    fun aKnownSenderIsToldWithoutLookingUpTheReachableWatches() = runBlocking {
        var lookups = 0
        assertEquals(listOf("watch-a"), watchDroppedCommandTargetIds(setOf("watch-a")) { lookups++; emptyList() })
        assertEquals(0, lookups)
        assertEquals(listOf("watch-a", "watch-b"), watchDroppedCommandTargetIds(setOf("watch-a", null)) { lookups++; listOf("watch-a", "watch-b") })
        assertEquals(1, lookups)
    }

    // Phase 11 audit: these two drops were only logged.
    @Test
    fun aCommandPushedOutOfAFullQueueOrRefusedByTheAiQueueIsReported() = runBlocking {
        val told = mutableListOf<Set<String?>>()
        val started = MutableStateFlow(0)
        val full = WatchUiCommandQueue(this, started, { _, _ -> true }, ::elapsed, maxAgeMillis = 60_000L, warn = {}, onExpired = { told += it })
        full.submit(read, sourceNodeId = "watch-first")
        repeat(32) { full.submit(read, sourceNodeId = "watch-b") }
        assertEquals(listOf(setOf<String?>("watch-first")), told)
        started.value = 1
        delay(200)

        told.clear()
        val stopped = MutableStateFlow(0)
        val refusing = WatchUiCommandQueue(this, stopped, { _, _ -> false }, ::elapsed, maxAgeMillis = 60_000L, warn = {}, onExpired = { told += it })
        refusing.submit(read, sourceNodeId = "watch-c")
        stopped.value = 1
        delay(200)
        assertEquals(listOf(setOf<String?>("watch-c")), told)
    }

    @Test
    fun nullActivityCountKeepsTheImmediateHandover() = runBlocking {
        val bridge = mutableListOf<FutachaAiCommand>()
        val queue = WatchUiCommandQueue(this, null, { c, _ -> bridge += c; true }, ::elapsed, warn = {})
        queue.submit(read)
        assertEquals(listOf(read), bridge)
    }
}
