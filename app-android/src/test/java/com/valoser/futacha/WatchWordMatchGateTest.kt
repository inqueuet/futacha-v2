package com.valoser.futacha

import com.valoser.futacha.shared.classic.watchWordMatches
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The history refresh keeps its watch-word matches for the watch only through its mode's commit gate: a mode switched
 * while the store opened or the write waited (the gate refuses) writes nothing. Before, the generation was checked once
 * before both, and the write went on after a switch.
 */
@RunWith(RobolectricTestRunner::class)
class WatchWordMatchGateTest {
    private val context = RuntimeEnvironment.getApplication()
    private val databaseName = "watch_word_match_gate_${System.nanoTime()}.db"
    private lateinit var store: AndroidCompatibilityStore

    @After fun cleanUp() {
        if (::store.isInitialized) runBlocking { store.closeForTest() }
        context.deleteDatabase(databaseName)
    }

    private val match = CatalogWatchAlertMatch(
        threadId = "123", boardId = "may-b", boardName = "虹裏", boardUrl = "https://may.2chan.net/b/futaba.php",
        title = "猫", titleImageUrl = "", replyCount = 3, detectedAtEpochMillis = 1_000L,
    )

    @Test fun aGateThatRefusesKeepsNothing() = runBlocking {
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        var asked = 0
        keepWatchWordMatchesForTheWatch(store, listOf(match)) { _ -> asked++; false }
        assertEquals(1, asked)
        assertEquals(emptyList<Any>(), watchWordMatches(store).load(2_000L))
    }

    @Test fun theWriteRunsInsideTheGate() = runBlocking {
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        var inside = false
        var writtenInside = false
        keepWatchWordMatchesForTheWatch(store, listOf(match)) { commit ->
            inside = true
            commit()
            writtenInside = watchWordMatches(store).load(2_000L).isNotEmpty()
            inside = false
            true
        }
        assertTrue(writtenInside)
        assertEquals(listOf("123"), watchWordMatches(store).load(2_000L).map { it.history.threadNo })
        assertTrue(!inside)
    }

    /**
     * A listed thread found gone is recorded so, through the gate, and only while a watch is there to list it. Before,
     * nothing asked about these threads and they stayed live on the watch until their 7 days passed.
     */
    @Test fun aThreadFoundGoneIsRecordedThroughTheGateWhileAWatchIsThere() = runBlocking {
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        val now = System.currentTimeMillis()
        fun found(id: String) = match.copy(threadId = id, detectedAtEpochMillis = now - 60_000L)
        val open: suspend (suspend () -> Unit) -> Boolean = { commit -> commit(); true }
        keepWatchWordMatchesForTheWatch(store, listOf(found("1"), found("2"), found("3")), open)
        suspend fun live() = watchWordMatches(store).load(now).filter { it.active }.map { it.history.threadNo }.toSet()
        val asked = mutableListOf<String>()
        suspend fun check(watch: Boolean, gate: suspend (suspend () -> Unit) -> Boolean) = checkWatchWordMatchesForTheWatch(store, { watch }, { result ->
            asked += result.history.threadNo
            when (result.history.threadNo) {
                "1" -> ThreadPresence.GONE
                "2" -> ThreadPresence.UNKNOWN
                else -> throw java.io.IOException("no answer")
            }
        }, gate)
        check(watch = false, open)
        assertEquals(emptyList<String>(), asked)
        check(watch = true) { false } // the mode changed: nothing is written
        assertEquals(listOf("1", "2", "3"), asked.sorted())
        assertEquals(setOf("1", "2", "3"), live())
        check(watch = true, open)
        assertEquals(setOf("2", "3"), live()) // an unknown answer and a failure are not "gone"
    }
}
