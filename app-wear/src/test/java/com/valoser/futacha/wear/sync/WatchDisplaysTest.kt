package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.asAllowedNow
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
 * request lost it, and a failure of any of them was thrown to the save. The notice is a target with its own retries, and
 * every target shows what the store published at that moment.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchDisplaysTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val snapshot = WatchSnapshot(1L, emptyList(), emptyList(), emptyList(), 0, 0)
    private val titled = snapshot.copy(threads = listOf(WatchThreadSummary(
        "1", "may-b", "虹裏", "https://may.2chan.net/b/", "題", null, 3, null, 0, 1L, false, emptyList())))

    private class Fake : WatchDisplays.Targets {
        val calls = mutableListOf<String>()
        var failing = setOf<String>()
        /** Refused with an answer (not thrown), as the system's notification calls answer. */
        var refusing = setOf<String>()
        val noticesPosted = mutableListOf<WatchSnapshot?>()
        /** Runs inside the next notice post, before it answers (a request that comes while a post is under way). */
        var duringPost: (() -> Unit)? = null
        override fun notice(context: Context, snapshot: WatchSnapshot?): WatchDisplays.NoticeAnswer {
            val during = duringPost?.also { duringPost = null }
            // A post lands as its call ends: one made meanwhile, and ended first, is overwritten by this one.
            during?.invoke()
            noticesPosted += snapshot
            return answer("notice")
        }
        override fun removeNotice(context: Context) = answer("remove")
        override fun tile(context: Context) = call("tile")
        override fun complication(context: Context) = call("complication")
        private fun answer(what: String): WatchDisplays.NoticeAnswer {
            call(what)
            return if (what in refusing) WatchDisplays.NoticeAnswer.Refused else WatchDisplays.NoticeAnswer.Taken
        }
        private fun call(what: String) {
            calls += what
            if (what in failing) throw IllegalStateException("$what refused")
        }
    }

    /** What the store shows, as the displays read it. */
    private var current: WatchSnapshot? = snapshot

    private fun setUp(): Triple<TestScope, Fake, WatchDisplays> {
        val scope = TestScope(StandardTestDispatcher())
        val fake = Fake()
        val displays = WatchDisplays(
            scope, shownNow = { current }, elapsedMillis = { scope.testScheduler.currentTime + 1_000_000L },
            minIntervalMillis = 60_000L, targets = fake,
        )
        return Triple(scope, fake, displays)
    }

    @Test fun theTileComesFirstAndTheComplicationOnlyWhenTheCountMayChange() {
        val (scope, fake, displays) = setUp()
        displays.shown(context, WatchDisplays.Urgency.Spaced, unreadMayChange = false)
        assertEquals(listOf("notice", "tile"), fake.calls)
        scope.advanceTimeBy(61_000L); scope.runCurrent()
        displays.shown(context, WatchDisplays.Urgency.Spaced)
        assertEquals(listOf("notice", "tile", "notice", "tile", "complication"), fake.calls)
    }

    @Test fun requestsInsideTheIntervalAreSentOnceAfterItCarryingWhatIsOwed() {
        val (scope, fake, displays) = setUp()
        displays.shown(context, WatchDisplays.Urgency.Spaced, unreadMayChange = false)
        displays.shown(context, WatchDisplays.Urgency.Spaced)
        displays.shown(context, WatchDisplays.Urgency.Spaced, unreadMayChange = false)
        assertEquals(listOf("notice", "tile", "notice", "notice"), fake.calls)
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        assertEquals(listOf("notice", "tile", "notice", "notice", "tile", "complication"), fake.calls)
        assertEquals(mapOf("notice" to (3L to 3L), "tile" to (3L to 3L), "complication" to (1L to 1L)), displays.generationsForTest())
    }

    @Test fun aFailedRequestIsKeptOwedAndTriedAgain() {
        val (scope, fake, displays) = setUp()
        fake.failing = setOf("complication", "notice")
        displays.shown(context, WatchDisplays.Urgency.Spaced) // nothing thrown
        assertEquals(mapOf("notice" to (1L to 0L), "tile" to (1L to 1L), "complication" to (1L to 0L)), displays.generationsForTest())
        fake.failing = emptySet()
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        // The notice is tried again like the others: before, a failed post was only logged.
        assertEquals(listOf("notice", "tile", "complication", "notice", "complication"), fake.calls)
        assertEquals(mapOf("notice" to (1L to 1L), "tile" to (1L to 1L), "complication" to (1L to 1L)), displays.generationsForTest())
    }

    @Test fun aRequestThatKeepsFailingStopsAfterTheRetriesUntilTheNextSave() {
        val (scope, fake, displays) = setUp()
        fake.failing = setOf("tile")
        displays.shown(context, WatchDisplays.Urgency.Spaced, unreadMayChange = false)
        scope.advanceTimeBy(60_001L * 20); scope.runCurrent()
        val tries = fake.calls.count { it == "tile" }
        assertEquals(6, tries) // the first and 5 retries
        fake.failing = emptySet()
        displays.shown(context, WatchDisplays.Urgency.Spaced, unreadMayChange = false)
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        assertEquals(mapOf("notice" to (2L to 2L), "tile" to (2L to 2L), "complication" to (0L to 0L)), displays.generationsForTest())
    }

    /** Titles hidden under the phone's lock go to the tile now: they waited for the spacing, and a frozen process kept them shown. */
    @Test fun titlesThatStopShowingAreAskedAtOnceInsideTheInterval() {
        val (_, fake, displays) = setUp()
        displays.shown(context, WatchDisplays.Urgency.Spaced)
        displays.shown(context, WatchDisplays.Urgency.AtOnce, unreadMayChange = false)
        assertEquals(listOf("notice", "tile", "complication", "notice", "tile"), fake.calls)
        assertEquals(mapOf("notice" to (2L to 2L), "tile" to (2L to 2L), "complication" to (1L to 1L)), displays.generationsForTest())
    }

    @Test fun aSnapshotIsAtOnceOnlyWhenItHidesTitlesThatShowed() {
        val hidden = titled.asAllowedNow(titlesHiddenNow = true)
        assertEquals(WatchDisplays.Urgency.AtOnce, WatchDisplays.urgencyOf(titled, hidden))
        assertEquals(WatchDisplays.Urgency.Spaced, WatchDisplays.urgencyOf(hidden, hidden.copy(generatedAtMillis = 2L)))
        assertEquals(WatchDisplays.Urgency.Spaced, WatchDisplays.urgencyOf(hidden, titled))
        assertEquals(WatchDisplays.Urgency.Spaced, WatchDisplays.urgencyOf(null, hidden))
    }

    /**
     * Under the phone's lock a refused post of the notice leaves the old one, with its title, on the watch: it is removed
     * at once instead, and both are tried again until the post is taken. Before, the refusal was only logged.
     */
    @Test fun aNoticeRefusedUnderTheLockIsRemovedAndTriedAgainUntilTaken() {
        val (scope, fake, displays) = setUp()
        val hidden = titled.asAllowedNow(titlesHiddenNow = true)
        current = hidden
        fake.refusing = setOf("notice", "remove")
        displays.shown(context, WatchDisplays.Urgency.AtOnce, unreadMayChange = false)
        assertEquals(listOf("notice", "remove", "tile"), fake.calls)
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        assertEquals("the post and the removal are tried again", listOf("notice", "remove", "tile", "notice", "remove"), fake.calls)
        fake.refusing = emptySet()
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        assertEquals(listOf("notice", "remove", "tile", "notice", "remove", "notice"), fake.calls)
        assertEquals(1L to 1L, displays.generationsForTest()["notice"])
        assertEquals("only the hidden snapshot reaches the notice", setOf(hidden), fake.noticesPosted.toSet())
        scope.advanceTimeBy(60_001L * 10); scope.runCurrent()
        assertEquals("nothing more once taken", 6, fake.calls.size)
    }

    /** With titles allowed a refused post is tried again too, without removing what shows. */
    @Test fun aNoticeRefusedWithTitlesAllowedIsTriedAgainWithoutRemoval() {
        val (scope, fake, displays) = setUp()
        current = titled
        fake.refusing = setOf("notice")
        displays.shown(context, WatchDisplays.Urgency.Spaced, unreadMayChange = false)
        fake.refusing = emptySet()
        scope.advanceTimeBy(60_001L); scope.runCurrent()
        assertEquals(listOf("notice", "tile", "notice"), fake.calls)
        assertEquals(1L to 1L, displays.generationsForTest()["notice"])
    }

    /**
     * A post under way when the lock hides what shows (and asks again) is posted again at once with the hidden snapshot:
     * the last post is of what shows last, not the titled one that was being posted.
     */
    /**
     * A post that lands after a newer request (and its own post) leaves the newer one owed: what shows then is posted again,
     * so the notice keeps no title the lock hid in between.
     */
    @Test fun aPostUnderWayWhenWhatShowsChangesIsPostedAgainWithWhatShowsThen() {
        val (_, fake, displays) = setUp()
        current = titled
        val hidden = titled.asAllowedNow(titlesHiddenNow = true)
        fake.duringPost = {
            current = hidden
            displays.shown(context, WatchDisplays.Urgency.AtOnce, unreadMayChange = false)
        }
        displays.shown(context, WatchDisplays.Urgency.Spaced, unreadMayChange = false)
        assertEquals("the newer post lands first, then the older one", listOf(hidden, titled), fake.noticesPosted.take(2))
        assertEquals("posted again with what shows last", hidden, fake.noticesPosted.last())
        assertEquals(3, fake.noticesPosted.size)
        assertEquals(2L to 2L, displays.generationsForTest()["notice"])
    }
}
