package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.testing.SplitPreferences.Outcome
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A commit that fails the way Android's do: the memory takes the new values, the disk keeps the earlier ones, and the
 * answer is false (or the write lands and its answer is lost). Every commit of every way to save (a whole snapshot, a
 * read-aloud-only change, a read-aloud update, marking a thread read) is made to fail so, alone and then with every commit of the phone's
 * resend failing too, with the store showing a snapshot and on a cold start showing nothing yet. What the watch promises:
 *
 * - it acknowledges (saved or already current) only what a new process reads afterwards;
 * - what it shows does not change on a save that did not reach the disk;
 * - the phone's resend of the same snapshot, once a commit works, is written and acknowledged, and a new process reads it.
 *
 * The earlier code read the snapshot back after a failed commit, found it in memory, and acknowledged it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchSnapshotMemoryOnlySweepTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis()
    private val g = now - 60_000L
    private var commits = 0
    private var decide: (Int) -> Outcome = { Outcome.WRITE }
    private val files = mutableMapOf<String, SplitPreferences>()

    private fun status(index: Int) = WatchReadAloudStatus(
        "may-b", "https://may.2chan.net/b/", "123", WatchReadAloudPlaybackState.Speaking, "$index", index, 10, g + index
    )

    private fun snapshot(generatedAt: Long, title: String = "スレ", reading: WatchReadAloudStatus? = null) = WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = listOf(WatchBoard("may-b", "may/b", "二次元", "https://may.2chan.net/b/", false)),
        threads = listOf(
            WatchThreadSummary("123", "may-b", "may/b", "https://may.2chan.net/b/", title, null, 10, 8, 2, 0L, false, emptyList(), reading)
        ),
        watchWords = emptyList(),
        unreadTotal = 2,
        watchMatchTotal = 0,
    )

    // The lock's word (hideTitlesUpTo) is in WatchTitlesHiddenAcrossRestartTest: its promise is another one.
    private enum class Entry { WholeSnapshot, SameTime, ReadAloudOnly, MarkRead, ReadAloudUpdate }

    /**
     * What the phone sends for [entry] (null: marking read, which the watch does by itself and never acknowledges, and
     * the read-aloud update, which is no snapshot).
     */
    private fun sent(entry: Entry): WatchSnapshot? = when (entry) {
        Entry.WholeSnapshot -> snapshot(g + 1_000L, title = "次", reading = status(2))
        Entry.SameTime -> snapshot(g, title = "同じ時刻の次", reading = status(3))
        Entry.ReadAloudOnly -> snapshot(g, reading = status(4))
        Entry.MarkRead, Entry.ReadAloudUpdate -> null
    }

    /** True when the watch acknowledges (saved or already current), as the listener does. */
    private suspend fun run(entry: Entry): Boolean {
        if (entry == Entry.ReadAloudUpdate) {
            return WatchSnapshotStore.applyReadAloudStatusUpdate(
                context, WatchReadAloudStatusUpdate(status(5), g + 5, sessionId = 7L, sequence = 1L, sessionOrder = 1L)
            )
        }
        val snapshot = sent(entry) ?: run {
            WatchSnapshotStore.markThreadRead(context, "https://may.2chan.net/b/", "123", Int.MAX_VALUE)
            return false
        }
        return when (WatchSnapshotStore.saveWithResult(context, snapshot)) {
            WatchSnapshotSaveResult.Saved, WatchSnapshotSaveResult.AlreadyCurrent -> true
            WatchSnapshotSaveResult.Rejected, WatchSnapshotSaveResult.NotWritten -> false
        }
    }

    @Before fun install() {
        files.clear()
        commits = 0
        decide = { Outcome.WRITE }
        WatchPreferences.forTest = { name ->
            files.getOrPut(name) { SplitPreferences { decide(commits++) } }
        }
        WatchSnapshotStoreAccess.forget()
    }

    @After fun uninstall() {
        WatchPreferences.forTest = null
        WatchSnapshotStoreAccess.forget()
    }

    /** The running process ends: a new one reads what the disks hold, and the run goes on in it. */
    private suspend fun readByANewProcess(): WatchSnapshot? {
        files.values.forEach(SplitPreferences::restart)
        WatchSnapshotStoreAccess.forget()
        WatchSnapshotStore.loadPersisted(context)
        return WatchSnapshotStore.observe().value
    }

    /** What a new process would read from the disks now, the running process (its memory and its store) left as it is. */
    private suspend fun readFromDisks(): WatchSnapshot? {
        val held = WatchSnapshotStoreAccess.held()
        val copies = files.mapValues { (_, prefs) -> SplitPreferences().apply { preset(prefs.onDisk()) } }
        WatchPreferences.forTest = { name -> copies[name] ?: SplitPreferences() }
        WatchSnapshotStoreAccess.forget()
        WatchSnapshotStore.loadPersisted(context)
        val read = WatchSnapshotStore.observe().value
        WatchPreferences.forTest = { name -> files.getOrPut(name) { SplitPreferences { decide(commits++) } } }
        WatchSnapshotStoreAccess.restore(held)
        return read
    }

    private suspend fun start(): WatchSnapshot? {
        decide = { Outcome.WRITE }
        assertTrue(WatchSnapshotStore.save(context, snapshot(g)))
        assertTrue(WatchSnapshotStore.save(context, snapshot(g, reading = status(1))))
        return readByANewProcess()
    }

    @Test fun noCommitThatFailsInMemoryOnlyIsEverAcknowledged() = runBlocking {
        val made = mutableMapOf<Pair<Entry, Outcome>, Int>()
        for (entry in Entry.entries) {
            install(); val before = start()
            val first = commits
            assertTrue("$entry: the clean run", run(entry) || entry == Entry.MarkRead)
            val count = commits - first
            val after = readByANewProcess()
            assertNotEquals("$entry changes something", before, after)
            assertTrue("$entry: commits counted", count > 0)
            val starts = if (entry == Entry.MarkRead) listOf(false) else listOf(false, true)
            for (k in 0 until count) for (outcome in listOf(Outcome.FAIL, Outcome.LOST)) for (resendFails in listOf(false, true)) for (cold in starts) {
                val where = "$entry, $outcome at commit $k, resend ${if (resendFails) "failing" else "working"}${if (cold) ", on a cold start" else ""}"
                install(); assertEquals(before, start())
                // A start woken by the listener alone: nothing is shown yet when the snapshot arrives.
                if (cold) { files.values.forEach(SplitPreferences::restart); WatchSnapshotStoreAccess.forget() }
                val base = commits
                decide = { n -> if (n - base == k) outcome else Outcome.WRITE }
                val said = run(entry)
                made.merge(entry to outcome, files.values.sumOf { it.made[outcome] ?: 0 }, Int::plus)
                val shown = WatchSnapshotStore.observe().value
                val onDisk = readFromDisks()
                assertTrue("$where: the disk holds what was there or the new: $onDisk", onDisk == before || onDisk == after)
                if (said) assertEquals("$where: acknowledged, so a new process reads it", after, onDisk)
                // On a cold start a read-aloud update whose order was not written leaves nothing shown, as it found it:
                // the app and the tile load what is stored themselves.
                val nothingShownYet = cold && entry == Entry.ReadAloudUpdate && shown == null
                if (!said && entry != Entry.MarkRead && !nothingShownYet) {
                    assertEquals("$where: shown unchanged by a save not acknowledged", before, shown)
                }
                if (shown == after) assertEquals("$where: shown, so a new process reads it", after, onDisk)
                if (entry == Entry.MarkRead) continue
                // The phone sends it again (no ACK came).
                decide = if (resendFails) ({ Outcome.FAIL }) else ({ Outcome.WRITE })
                val saidAgain = run(entry)
                if (resendFails) {
                    if (!said) assertEquals("$where: every commit failing is never acknowledged", false, saidAgain)
                } else {
                    // An update already shown is not saved again and says so; what counts is the disk.
                    if (entry != Entry.ReadAloudUpdate) assertTrue("$where: the resend is acknowledged once a commit works", saidAgain)
                    assertEquals("$where: a new process reads what was sent again", after, readFromDisks())
                }
                if (saidAgain) assertEquals("$where: a new process reads what was acknowledged", after, readFromDisks())
            }
        }
        for (entry in Entry.entries) for (outcome in listOf(Outcome.FAIL, Outcome.LOST)) {
            assertTrue("$outcome was never made in $entry", (made[entry to outcome] ?: 0) > 0)
        }
    }

}
