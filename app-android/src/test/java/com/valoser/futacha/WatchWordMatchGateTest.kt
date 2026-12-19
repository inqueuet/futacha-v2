package com.valoser.futacha

import com.valoser.futacha.shared.classic.watchWordMatches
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
}
