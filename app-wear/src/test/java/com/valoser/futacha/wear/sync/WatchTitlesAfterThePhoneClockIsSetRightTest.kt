package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.testing.SplitPreferences.Outcome
import com.valoser.futacha.shared.watch.WATCH_LOCKED_THREAD_TITLE
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchReadAloudOrder
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.WatchTitlesHiddenWord
import com.valoser.futacha.shared.watch.asAllowedNow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The phone's clock was hours ahead when its app lock was set, and was set right before the lock was taken off: every
 * history made since carries an earlier time than the lock's word. The phone sends with its lock where it stood among its
 * snapshots (no clock), and each snapshot carries its own place.
 *
 * What the watch promises: a history with titles made after the lock's word shows them at once, in this process and a
 * later one, whichever way it came in and whichever commit failed; an alert detected since shows its titles. A history
 * made at or before the word keeps no titles whatever its time (a clock set back made one look later). A word with no
 * order (an older phone) turns the comparison off: the clock decides as before. A lock set again hides again.
 *
 * Before, the watch went by the phone clock only: the titles stayed hidden until the phone clock passed the time of the
 * lock again, and a history made before the lock under a clock later set back showed its titles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchTitlesAfterThePhoneClockIsSetRightTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis() - 60_000L
    private val ahead = now + 6 * HOUR
    private var commits = 0
    private var decide: (Int) -> Outcome = { Outcome.WRITE }
    private val files = mutableMapOf<String, SplitPreferences>()
    private val published = CopyOnWriteArrayList<WatchSnapshot?>()
    private var watching: CoroutineScope? = null

    private fun snapshot(generatedAt: Long, title: String, sequence: Long) = WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = listOf(WatchBoard("may-b", "may/b", "二次元", "https://may.2chan.net/b/", false)),
        threads = listOf(
            WatchThreadSummary("123", "may-b", "may/b", "https://may.2chan.net/b/", title, null, 10, 8, 2, 0L, false, emptyList(), null)
        ),
        watchWords = emptyList(),
        unreadTotal = 2,
        watchMatchTotal = 0,
        sessionId = SESSION,
        sequence = sequence,
        sessionOrder = SESSION_ORDER,
    )

    private fun word(phoneMillis: Long, sequence: Long) =
        WatchTitlesHiddenWord(phoneMillis, WatchReadAloudOrder(SESSION_ORDER, SESSION, sequence))

    /** Made before the lock, with the clock ahead. */
    private val before = snapshot(ahead - 1_000L, "ロック前のスレ", 5)

    /** Made after the lock was taken off, with the clock set right. */
    private val after = snapshot(now, "ロック後のスレ", 6)

    private enum class Way { Listener, ReadBack }

    private suspend fun send(way: Way, snapshot: WatchSnapshot): Boolean = when (way) {
        Way.Listener -> WatchSnapshotStore.saveEncoded(context, Json.encodeToString(WatchSnapshot.serializer(), snapshot))
        Way.ReadBack -> WatchSnapshotStore.save(context, snapshot)
    }

    @Before fun install() {
        files.clear()
        commits = 0
        decide = { Outcome.WRITE }
        WatchPreferences.forTest = { name -> files.getOrPut(name) { SplitPreferences { decide(commits++) } } }
        WatchSnapshotStoreAccess.forget()
        published.clear()
        watching?.cancel()
        watching = CoroutineScope(Dispatchers.Unconfined).also { scope ->
            scope.launch { WatchSnapshotStore.observe().collect { published += it } }
        }
    }

    @After fun uninstall() {
        watching?.cancel()
        WatchPreferences.forTest = null
        WatchSnapshotStoreAccess.forget()
    }

    private fun newProcess() {
        files.values.forEach(SplitPreferences::restart)
        WatchSnapshotStoreAccess.forget()
    }

    /** As the alerts ask it: off the main thread (the preferences refuse it, and a refusal hides everything). */
    private suspend fun alertHidden(detectedAt: Long) = withContext(Dispatchers.IO) { WatchTitlesHiddenUpTo.hidden(context, detectedAt, madeOrder = null) }

    private fun shownTitles() = WatchSnapshotStore.observe().value?.threads.orEmpty().map { it.title }
    private fun titled(snapshot: WatchSnapshot?) = snapshot?.threads.orEmpty().any { it.title != WATCH_LOCKED_THREAD_TITLE }
    private fun beforeShownWithTitles() = published.any { shown -> shown?.threads.orEmpty().any { it.title == "ロック前のスレ" } }

    private suspend fun locked() {
        assertTrue(WatchSnapshotStore.save(context, before))
        WatchSnapshotStore.hideTitlesUpTo(context, word(ahead, 5)).join()
        assertFalse("hidden by the lock", titled(WatchSnapshotStore.observe().value))
    }

    @Test fun aHistoryWithTitlesMadeAfterTheLockShowsThemWhateverTheClock() = runBlocking {
        // The clean run first: how many commits the history made after the lock makes.
        locked()
        val first = commits
        assertTrue(WatchSnapshotStore.save(context, after))
        val count = commits - first
        assertTrue("the history commits something", count > 0)
        val made = mutableMapOf<Outcome, Int>()
        val faults = listOf<Pair<Int, Outcome>?>(null) + (0 until count).flatMap { k -> listOf(k to Outcome.FAIL, k to Outcome.LOST) }
        for (way in Way.entries) for (fault in faults) {
            val where = "$way, ${fault?.let { "${it.second} at commit ${it.first}" } ?: "no fault"}"
            install()
            locked()
            published.clear()
            val base = commits
            decide = { n -> if (fault != null && n - base == fault.first) fault.second else Outcome.WRITE }
            val saved = send(way, after)
            fault?.let { made.merge(it.second, files.values.sumOf { prefs -> prefs.made[it.second] ?: 0 }, Int::plus) }
            decide = { Outcome.WRITE }
            if (saved) assertEquals("$where: shown at once", listOf("ロック後のスレ"), shownTitles())
            newProcess()
            // Written as cleared when every commit went through: an alert of a later process shows its titles before
            // any history is loaded.
            if (saved && fault == null) assertFalse("$where: cleared on disk", alertHidden(now + 1L))
            WatchSnapshotStore.loadPersisted(context)
            if (saved) {
                assertEquals("$where: shown in a later process", listOf("ロック後のスレ"), shownTitles())
                // The state cleared on disk, or cleared again from the history stored: an alert detected now shows titles.
                assertFalse("$where: an alert detected since keeps no titles", alertHidden(now + 1L))
            }
            assertFalse("$where: the history made before the lock showed its titles", beforeShownWithTitles())
        }
        for (outcome in listOf(Outcome.FAIL, Outcome.LOST)) assertTrue("$outcome was never made", (made[outcome] ?: 0) > 0)
    }

    @Test fun aHistoryMadeBeforeTheLockStaysHiddenWhateverItsTime() = runBlocking {
        for (way in Way.entries) {
            install()
            // Nothing held; made before the lock under a clock that was set back afterwards: it carries a later time.
            WatchSnapshotStore.hideTitlesUpTo(context, word(now, 5)).join()
            newProcess()
            published.clear()
            assertTrue(send(way, snapshot(now + HOUR, "ロック前のスレ", 4)))
            WatchSnapshotStore.loadPersisted(context)
            assertTrue("$way: something is shown", published.any { it != null })
            assertEquals("$way: shown with titles", emptyList<WatchSnapshot?>(), published.filter(::titled))
        }
    }

    @Test fun aWordWithNoOrderTurnsTheComparisonOff() = runBlocking {
        locked()
        WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(ahead, null)).join()
        assertTrue(WatchSnapshotStore.save(context, after))
        assertFalse("the clock decides: made before the time of the lock", titled(WatchSnapshotStore.observe().value))
        // An ordered word turns it on again.
        WatchSnapshotStore.hideTitlesUpTo(context, word(ahead, 6)).join()
        assertTrue(WatchSnapshotStore.save(context, snapshot(now + 1L, "次のスレ", 7)))
        assertEquals(listOf("次のスレ"), shownTitles())
    }

    @Test fun aWordWithNoOrderToldBeforeTheStateIsReadTurnsItOffToo() = runBlocking {
        locked()
        newProcess()
        // Told before anything of the new process read the state from disk.
        WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(ahead, null)).join()
        assertTrue(WatchSnapshotStore.save(context, after))
        assertFalse(titled(WatchSnapshotStore.observe().value))
    }

    @Test fun aLockSetAgainAfterTheTitlesCameBackHidesThemAgain() = runBlocking {
        locked()
        assertTrue(WatchSnapshotStore.save(context, after))
        assertEquals(listOf("ロック後のスレ"), shownTitles())
        WatchSnapshotStore.hideTitlesUpTo(context, word(now + 10L, 6)).join()
        assertFalse("the held history is hidden", titled(WatchSnapshotStore.observe().value))
        published.clear()
        // The same history again (read back), and in a later process.
        val _ = WatchSnapshotStore.save(context, after)
        newProcess()
        WatchSnapshotStore.loadPersisted(context)
        val _ = WatchSnapshotStore.save(context, after)
        assertEquals(emptyList<WatchSnapshot?>(), published.filter(::titled))
    }

    /** A history without titles made after the word is one the phone hid itself (a later lock): it proves nothing. */
    @Test fun aHistoryWithoutTitlesProvesNothing() = runBlocking {
        locked()
        assertTrue(WatchSnapshotStore.save(context, after.asAllowedNow(titlesHiddenNow = true)))
        assertEquals(ahead, WatchTitlesHiddenUpTo.upToKnown())
        assertTrue(alertHidden(now))
    }

    private companion object {
        const val HOUR = 60 * 60_000L
        const val SESSION = 77L
        const val SESSION_ORDER = (3L shl 40) or 12_345L
    }
}
