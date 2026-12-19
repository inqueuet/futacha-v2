package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WatchSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The notice, the tile and the unread complication after a save (2026-12-15): spaced, carried until the system took
 * them, never thrown to the save. Before, the complication's owed mark was cleared before its request and a failed
 * request lost it, and a failure of any of them was thrown to the save.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchDisplaysTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val snapshot = WatchSnapshot(1L, emptyList(), emptyList(), emptyList(), 0, 0)

    private class Fake : WatchDisplays.Targets {
        val calls = mutableListOf<String>()
        var failing = setOf<String>()
        override fun notice(context: Context, snapshot: WatchSnapshot) = call("notice")
        override fun tile(context: Context) = call("tile")
        override fun complication(context: Context) = call("complication")
        private fun call(what: String) {
            calls += what
            if (what in failing) throw IllegalStateException("$what refused")
        }
    }

    private fun setUp(): Triple<TestScope, Fake, WatchDisplays> {
        val scope = TestScope(StandardTestDispatcher())
        val fake = Fake()
        val displays = WatchDisplays(scope, elapsedMillis = { scope.testScheduler.currentTime + 1_000_000L }, minIntervalMillis = 60_000L, targets = fake)
        return Triple(scope, fake, displays)
    }

    @Test fun theTileComesFirstAndTheComplicationOnlyWhenTheCountMayChange() {
        val (scope, fake, displays) = setUp()
        displays.shown(context, snapshot, unreadMayChange = false)
        assertEquals(listOf("notice", "tile"), fake.calls)
        scope.advanceTimeBy(61_000L); scope.runCurrent()
        displays.shown(context, snapshot)
        assertEquals(listOf("notice", "tile", "notice", "tile", "complication"), fake.calls)
    }

    @Test fun requestsInsideTheIntervalAreSentOnceAfterItCarryingWhatIsOwed() {
        val (scope, fake, displays) = setUp()
        displays.shown(context, snapshot, unreadMayChange = false)
        displays.shown(context, snapshot)
        displays.shown(context, snapshot, unreadMayChange = false)
        assertEquals(listOf("notice", "tile", "notice", "notice"), fake.calls)
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        assertEquals(listOf("notice", "tile", "notice", "notice", "tile", "complication"), fake.calls)
        assertEquals(mapOf("tile" to (3L to 3L), "complication" to (1L to 1L)), displays.generationsForTest())
    }

    @Test fun aFailedRequestIsKeptOwedAndTriedAgain() {
        val (scope, fake, displays) = setUp()
        fake.failing = setOf("complication", "notice")
        displays.shown(context, snapshot) // nothing thrown
        assertEquals(mapOf("tile" to (1L to 1L), "complication" to (1L to 0L)), displays.generationsForTest())
        fake.failing = emptySet()
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        assertEquals(listOf("notice", "tile", "complication", "complication"), fake.calls)
        assertEquals(mapOf("tile" to (1L to 1L), "complication" to (1L to 1L)), displays.generationsForTest())
    }

    @Test fun aRequestThatKeepsFailingStopsAfterTheRetriesUntilTheNextSave() {
        val (scope, fake, displays) = setUp()
        fake.failing = setOf("tile")
        displays.shown(context, snapshot, unreadMayChange = false)
        scope.advanceTimeBy(60_001L * 20); scope.runCurrent()
        val tries = fake.calls.count { it == "tile" }
        assertEquals(6, tries) // the first and 5 retries
        fake.failing = emptySet()
        displays.shown(context, snapshot, unreadMayChange = false)
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        assertEquals(mapOf("tile" to (2L to 2L), "complication" to (0L to 0L)), displays.generationsForTest())
    }
}
