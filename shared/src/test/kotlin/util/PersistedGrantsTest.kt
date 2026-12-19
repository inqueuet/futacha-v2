package com.valoser.futacha.shared.util

import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The one owner of persisted grants: a grant goes back only when nobody held it before, nobody kept it and no holder has it
 * in hand, whatever order two holders of one folder start and end in, and however each ends (kept, given up, failed,
 * cancelled). Each failing grant call is an answer, and none runs on the caller's thread.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class PersistedGrantsTest {
    private class FakeSystem(heldBefore: Boolean) : GrantSystem {
        val held = Collections.synchronizedSet(HashSet<String>()).also { if (heldBefore) it += URI }
        val threads = Collections.synchronizedList(ArrayList<String>())
        var listFails = false
        var takeFails = false
        var releaseFails = false
        var releases = 0

        override fun heldFlags(uri: String): Int {
            threads += currentThreadName()
            if (listFails) throw SecurityException("the list did not read")
            return if (uri in held) FLAGS else 0
        }

        override fun take(uri: String, flags: Int) {
            threads += currentThreadName()
            if (takeFails) throw SecurityException("no persistable grant")
            held += uri
        }

        override fun release(uri: String, flags: Int) {
            threads += currentThreadName()
            releases++
            if (releaseFails) throw SecurityException("release refused")
            held -= uri
        }
    }

    private enum class End { KEEP, GIVE_UP, FAIL, CANCEL }

    /** The audit's order: A takes first, B picks the same folder while A checks it, A gives up after B kept it. */
    @Test
    fun theFirstPicksCleanUpLeavesTheGrantTheSecondKept() = runBlocking {
        val system = FakeSystem(heldBefore = false)
        val grants = PersistedGrants()
        val aChecking = CompletableDeferred<Unit>()
        val aMayEnd = CompletableDeferred<Unit>()
        val a = async { grants.withGrant(system, URI, FLAGS) { aChecking.complete(Unit); aMayEnd.await() } }
        aChecking.await()
        grants.withGrant(system, URI, FLAGS) { it.keep() }
        aMayEnd.complete(Unit)
        a.await()
        assertTrue(URI in system.held, "the folder B kept still has its grant")
        assertEquals(0, system.releases)
        assertEquals(emptySet(), grants.inHand())
    }

    /** Every order of two holders' starts and ends, every way each ends, held before or not. */
    @Test
    fun aGrantGoesBackOnlyWhenNobodyHeldItBeforeKeptItOrHasItInHand() = runBlocking {
        var runs = 0
        for (heldBefore in listOf(false, true)) for (endA in End.entries) for (endB in End.entries) for (order in ORDERS) {
            val system = FakeSystem(heldBefore)
            val grants = PersistedGrants()
            val started = mapOf('A' to CompletableDeferred<Unit>(), 'B' to CompletableDeferred())
            val mayEnd = mapOf('A' to CompletableDeferred<Unit>(), 'B' to CompletableDeferred())
            val ends = mapOf('A' to endA, 'B' to endB)
            val holders = HashMap<Char, kotlinx.coroutines.Deferred<Any?>>()
            for (step in order) {
                val who = step[1]
                if (step[0] == 's') {
                    holders[who] = async(start = CoroutineStart.UNDISPATCHED) {
                        runCatching {
                            grants.withGrant(system, URI, FLAGS) { hand ->
                                started.getValue(who).complete(Unit)
                                mayEnd.getValue(who).await()
                                when (ends.getValue(who)) {
                                    End.KEEP -> hand.keep()
                                    End.GIVE_UP -> Unit
                                    End.FAIL -> throw IllegalStateException("the block failed")
                                    End.CANCEL -> throw CancellationException("cancelled")
                                }
                            }
                        }
                    }
                    started.getValue(who).await()
                    assertTrue(URI in system.held, "in hand: $heldBefore $endA $endB $order")
                } else {
                    mayEnd.getValue(who).complete(Unit)
                    holders.getValue(who).await()
                    yield()
                    val other = if (who == 'A') 'B' else 'A'
                    val otherInHand = other in holders && !holders.getValue(other).isCompleted
                    if (otherInHand) assertTrue(URI in system.held, "$who ended while $other has it: $heldBefore $endA $endB $order")
                }
            }
            val kept = endA == End.KEEP || endB == End.KEEP
            assertEquals(heldBefore || kept, URI in system.held, "held before $heldBefore, A $endA, B $endB, $order")
            // Two holders one after the other may each give it back once; never while one has it in hand (checked above).
            assertTrue(system.releases <= 2, "released ${system.releases} times")
            if (heldBefore) assertEquals(0, system.releases, "held before, A $endA, B $endB, $order")
            assertEquals(emptySet(), grants.inHand())
            runs++
        }
        assertEquals(2 * 4 * 4 * ORDERS.size, runs)
    }

    @Test
    fun aListThatDoesNotReadOrARefusedTakeIsAnAnswerAndTheBlockNeverRuns() = runBlocking {
        for (fail in listOf("list", "take")) {
            val system = FakeSystem(heldBefore = false).apply { if (fail == "list") listFails = true else takeFails = true }
            val grants = PersistedGrants()
            var ran = false
            val hold = grants.withGrant(system, URI, FLAGS) { ran = true }
            assertTrue(hold is GrantHold.NotTaken, "$fail: $hold")
            assertFalse(ran)
            assertFalse(URI in system.held)
            assertEquals(0, system.releases)
            assertEquals(emptySet(), grants.inHand())
        }
    }

    @Test
    fun aRefusedReleaseLeavesTheGrantAndForgetsTheHolder() = runBlocking {
        val system = FakeSystem(heldBefore = false).apply { releaseFails = true }
        val grants = PersistedGrants()
        assertTrue(grants.withGrant(system, URI, FLAGS) { } is GrantHold.Ran)
        assertEquals(1, system.releases)
        assertTrue(URI in system.held, "left persisted: the safe side")
        assertEquals(emptySet(), grants.inHand())
    }

    @Test
    fun noGrantCallRunsOnTheCallersThread() {
        val caller = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "the-caller") }
        try {
            runBlocking(caller.asCoroutineDispatcher()) {
                val system = FakeSystem(heldBefore = false)
                PersistedGrants().withGrant(system, URI, FLAGS) { }
                assertEquals(3, system.threads.size, "list, take, release")
                assertTrue(system.threads.none { it == "the-caller" }, "${system.threads}")
            }
        } finally {
            caller.shutdown()
        }
    }

    @Test
    fun aLeftoverIsGivenBackOnlyWhileNoHolderHasItInHand() = runBlocking {
        val system = FakeSystem(heldBefore = true)
        val grants = PersistedGrants()
        val inHand = CompletableDeferred<Unit>()
        val mayEnd = CompletableDeferred<Unit>()
        val holder = async { grants.withGrant(system, URI, FLAGS) { inHand.complete(Unit); mayEnd.await(); it.keep() } }
        inHand.await()
        withContext(kotlinx.coroutines.Dispatchers.Default) { grants.releaseLeftover(system, URI, FLAGS) }
        assertTrue(URI in system.held)
        mayEnd.complete(Unit)
        holder.await()
        grants.releaseLeftover(system, URI, FLAGS)
        assertFalse(URI in system.held)
    }

    /** The system's list bit by bit: read (1) and write (2) of one document, each persisted or not. */
    private class BitSystem(var held: Int) : GrantSystem {
        val calls = Collections.synchronizedList(ArrayList<String>())
        var onTake: () -> Unit = {}
        override fun heldFlags(uri: String): Int = held
        override fun take(uri: String, flags: Int) { calls += "take $flags"; held = held or flags; onTake() }
        override fun release(uri: String, flags: Int) { calls += "release $flags"; held = held and flags.inv() }
    }

    /**
     * Every grant held before (none, read, write, both), against every end of the pick (kept, given up, failed,
     * cancelled): what was held before is held after, and only the bits the pick added go back unless it was kept.
     */
    @Test
    fun onlyTheBitsAPickAddedGoBack() = runBlocking {
        var runs = 0
        for (before in 0..3) for (end in End.entries) {
            val system = BitSystem(before)
            val grants = PersistedGrants()
            val _ = runCatching {
                grants.withGrant(system, URI, FLAGS) { hand ->
                    assertEquals(FLAGS and before.inv(), hand.addedFlags, "before=$before")
                    when (end) {
                        End.KEEP -> hand.keep()
                        End.GIVE_UP -> Unit
                        End.FAIL -> error("the check failed")
                        End.CANCEL -> throw CancellationException("cancelled")
                    }
                }
            }
            val expected = if (end == End.KEEP) FLAGS else before
            assertEquals(expected, system.held, "held before $before, $end: ${system.calls}")
            assertTrue(system.calls.none { it == "release 0" }, "${system.calls}")
            assertEquals(emptySet(), grants.inHand())
            runs++
        }
        assertEquals(16, runs)
    }

    /**
     * Two holders of one address asking for different bits, ending in either order: a bit the first one took is never
     * "held before" for the second, and nothing either uses goes back while the other still holds the address. Then
     * every bit no one held before goes back once, unless kept.
     */
    @Test
    fun holdersAskingForDifferentBitsNeverGiveBackWhatTheOtherUses() = runBlocking {
        val asks = listOf(1, 2, 3)
        var runs = 0
        for (first in asks) for (second in asks) for (before in 0..3) for (firstEndsFirst in listOf(true, false)) for (keepOne in listOf(false, true)) {
            val system = BitSystem(before)
            val grants = PersistedGrants()
            val firstIn = CompletableDeferred<Unit>()
            val secondIn = CompletableDeferred<Unit>()
            val firstMayEnd = CompletableDeferred<Unit>()
            val secondMayEnd = CompletableDeferred<Unit>()
            val where = "first $first, second $second, held before $before, first ends first $firstEndsFirst, first kept $keepOne"
            val a = launch {
                grants.withGrant(system, URI, first) { hand ->
                    firstIn.complete(Unit)
                    firstMayEnd.await()
                    if (keepOne) hand.keep()
                }
            }
            firstIn.await()
            val b = launch {
                grants.withGrant(system, URI, second) { hand ->
                    assertEquals(second and before.inv(), hand.addedFlags, "$where: the first one's bits are not held before")
                    secondIn.complete(Unit)
                    secondMayEnd.await()
                }
            }
            secondIn.await()
            if (firstEndsFirst) {
                firstMayEnd.complete(Unit); a.join()
                assertEquals(before or first or second, system.held, "$where: given back under the second")
                secondMayEnd.complete(Unit); b.join()
            } else {
                secondMayEnd.complete(Unit); b.join()
                assertEquals(before or first or second, system.held, "$where: given back under the first")
                firstMayEnd.complete(Unit); a.join()
            }
            val expected = before or (if (keepOne) first else 0)
            assertEquals(expected, system.held, "$where: ${system.calls}")
            assertEquals(emptySet(), grants.inHand())
            runs++
        }
        assertEquals(144, runs)
    }

    /** A leftover goes back by the bits the save said it added; a save that added none gives nothing back. */
    @Test
    fun aLeftoverGivesBackOnlyTheBitsTheSaveAdded() = runBlocking {
        for (before in 0..3) {
            val system = BitSystem(FLAGS)
            PersistedGrants().releaseLeftover(system, URI, FLAGS and before.inv())
            assertEquals(before, system.held, "held before the save: $before (${system.calls})")
        }
    }

    /**
     * A cancel that comes while the grant is being taken (as the take answers on the IO thread) never leaves it taken
     * and uncounted: it goes back, and the block never runs.
     */
    @Test
    fun aCancelAsTheTakeAnswersGivesTheGrantBack() = runBlocking {
        for (before in 0..3) {
            val system = BitSystem(before)
            val grants = PersistedGrants()
            var ran = false
            lateinit var job: kotlinx.coroutines.Deferred<GrantHold<Unit>>
            system.onTake = { job.cancel() } // the take has happened; its answer comes back to a cancelled caller
            job = async { grants.withGrant(system, URI, FLAGS) { ran = true } }
            runCatching { job.await() }
            assertTrue("take 3" in system.calls, "before=$before: the take was reached (${system.calls})")
            assertFalse(ran, "before=$before")
            assertEquals(before, system.held, "before=$before: ${system.calls}")
            assertEquals(emptySet(), grants.inHand())
        }
    }

    private companion object {
        const val URI = "content://com.example.files/tree/primary%3ASaved"
        const val FLAGS = 3

        /** Starts (s) and ends (e) of A and B: each starts before it ends. */
        val ORDERS = listOf("sA", "sB", "eA", "eB").let { steps ->
            fun perms(list: List<String>): List<List<String>> =
                if (list.isEmpty()) listOf(emptyList()) else list.flatMap { head -> perms(list - head).map { listOf(head) + it } }
            perms(steps).filter { it.indexOf("sA") < it.indexOf("eA") && it.indexOf("sB") < it.indexOf("eB") }
        }
    }
}
