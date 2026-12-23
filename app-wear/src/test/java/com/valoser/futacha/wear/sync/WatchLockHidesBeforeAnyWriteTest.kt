package com.valoser.futacha.wear.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.watch.WATCH_LOCKED_THREAD_TITLE
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchReadAloudOrder
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.WatchTitlesHiddenWord
import com.valoser.futacha.wear.nav.marksReadWhenOpened
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The phone's lock word hides what the watch shows before anything is written: what is shown, the reading notice, the
 * tile and a later load lose the titles whatever the store's queue holds (full, or behind a write that does not end),
 * and whatever a save in progress decided before the word. The state of the lock is read again after a failed read, a
 * word with no order is not undone by a late ordered word of an earlier lock, an alert is placed by the phone's order,
 * and opening a thread under the lock marks nothing read.
 *
 * Before, the hiding was a piece of the queue's work (a full or stuck queue left the titles shown), the notice was given
 * the snapshot from before the hiding, one failed read hid everything until a restart, the late ordered word turned the
 * comparison on with the earlier order, an alert went by the clock alone, and choosing a row marked it read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchLockHidesBeforeAnyWriteTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val g = System.currentTimeMillis() - 10 * 60_000L
    private val files = mutableMapOf<String, SharedPreferences>()
    private val noticed = CopyOnWriteArrayList<WatchSnapshot?>()
    private var keptDisplays: WatchDisplays? = null
    private var work: CoroutineScope? = null
    /** Every stopped save is let go at the end, whatever the test did: a stuck one held the queue for the next test. */
    private val releases = CopyOnWriteArrayList<CountDownLatch>()

    private fun snapshot(generatedAt: Long, title: String, sequence: Long = 0L, newReplies: Int = 0) = WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = listOf(WatchBoard("may-b", "may/b", "二次元", "https://may.2chan.net/b/", false)),
        threads = listOf(
            WatchThreadSummary("123", "may-b", "may/b", "https://may.2chan.net/b/", title, null, 10, 10 - newReplies, newReplies, 0L, false, emptyList(), null)
        ),
        watchWords = emptyList(),
        unreadTotal = newReplies,
        watchMatchTotal = 0,
        sessionId = if (sequence > 0L) SESSION else 0L,
        sequence = sequence,
        sessionOrder = if (sequence > 0L) SESSION_ORDER else 0L,
    )

    private fun order(sequence: Long) = WatchReadAloudOrder(SESSION_ORDER, SESSION, sequence)

    private val before = snapshot(g, "ロック前のスレ")

    @Before fun install() {
        files.clear()
        WatchPreferences.forTest = { name -> files.getOrPut(name) { SplitPreferences() } }
        WatchSnapshotStoreAccess.forget()
        WatchSnapshotStore.saveStepHookForTest = null
        noticed.clear()
        if (keptDisplays == null) keptDisplays = WatchSnapshotStore.displays
        WatchSnapshotStore.displays = WatchDisplays(
            CoroutineScope(Dispatchers.Unconfined), shownNow = { WatchSnapshotStore.observe().value },
            targets = object : WatchDisplays.Targets {
                override fun notice(context: Context, snapshot: WatchSnapshot?): WatchDisplays.NoticeAnswer {
                    noticed += snapshot
                    return WatchDisplays.NoticeAnswer.Taken
                }
                override fun removeNotice(context: Context) = WatchDisplays.NoticeAnswer.Taken
                override fun tile(context: Context) = Unit
                override fun complication(context: Context) = Unit
            },
        )
        work?.cancel()
        work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After fun uninstall() {
        releases.forEach(CountDownLatch::countDown)
        releases.clear()
        WatchSnapshotStore.saveStepHookForTest = null
        work?.cancel()
        keptDisplays?.let { WatchSnapshotStore.displays = it }
        WatchPreferences.forTest = null
        WatchSnapshotStoreAccess.forget()
    }

    private fun titled(snapshot: WatchSnapshot?) = snapshot?.threads.orEmpty().any { it.title != WATCH_LOCKED_THREAD_TITLE }

    private val queue get() = WatchSnapshotStore::class.java.getDeclaredField("queue").apply { isAccessible = true }.get(WatchSnapshotStore) as WorkQueue

    private suspend fun until(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "not within 20 s: $what" }
            delay(10)
        }
    }

    /** The next save stops at its decision until [release] (a write that does not end). */
    private fun stopTheNextSave(release: CountDownLatch): CountDownLatch {
        releases += release
        val reached = CountDownLatch(1)
        val once = AtomicBoolean(true)
        WatchSnapshotStore.saveStepHookForTest = { step, after ->
            if (step == WatchSnapshotStore.SaveStep.Decided && !after && once.compareAndSet(true, false)) {
                reached.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
            true
        }
        return reached
    }

    /** Shown without titles at once; the notice told without waiting for the queue (off the caller's thread). */
    private suspend fun assertHiddenEverywhereNow(where: String) {
        assertFalse("$where: shown with titles", titled(WatchSnapshotStore.observe().value))
        until("$where: the notice is told") { noticed.isNotEmpty() }
        assertFalse("$where: the notice shows a title", titled(noticed.last()))
    }

    @Test fun theLockHidesAtOnceWhileAWriteDoesNotEnd() = runBlocking {
        withTimeout(20_000L) {
            assertTrue(WatchSnapshotStore.save(context, before))
            val release = CountDownLatch(1)
            val reached = stopTheNextSave(release)
            val stuck = work!!.launch { WatchSnapshotStore.save(context, snapshot(g + 1L, "保存中のスレ")) }
            assertTrue(withContext(Dispatchers.IO) { reached.await(20, TimeUnit.SECONDS) })
            noticed.clear()
            val hiding = WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null))
            assertHiddenEverywhereNow("a write that does not end")
            until("the cutoff is written off the queue") { !WatchTitlesHiddenUpTo.owesWrite() }
            release.countDown()
            listOf(stuck, hiding).joinAll()
            assertFalse("the save decided before the word shows titles", titled(WatchSnapshotStore.observe().value))
            assertFalse(titled(WatchSnapshotStore.getSnapshot(context)))
        }
    }

    @Test fun theLockHidesAtOnceWhenTheQueueIsFull() = runBlocking {
        withTimeout(20_000L) {
            assertTrue(WatchSnapshotStore.save(context, before))
            val release = CountDownLatch(1)
            val reached = stopTheNextSave(release)
            val saves = mutableListOf<Job>()
            saves += work!!.launch { WatchSnapshotStore.save(context, snapshot(g + 1L, "保存中のスレ")) }
            assertTrue(withContext(Dispatchers.IO) { reached.await(20, TimeUnit.SECONDS) })
            while (queue.inUse() < queue.maxRequests) {
                val n = queue.inUse()
                saves += work!!.launch { WatchSnapshotStore.save(context, snapshot(g + 2L + n, "待つスレ$n")) }
                until("a save waits") { queue.inUse() > n }
            }
            noticed.clear()
            val hiding = WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null))
            assertHiddenEverywhereNow("a full queue")
            hiding.join()
            assertFalse("the cutoff is owed to the disk", WatchTitlesHiddenUpTo.owesWrite())
            release.countDown()
            saves.joinAll()
            assertFalse(titled(WatchSnapshotStore.observe().value))
        }
    }

    /**
     * The word arrives while a save is between its decision and its publish: the notice, the tile (it reads the store)
     * and a reload each show no title.
     */
    @Test fun aLockBetweenTheDecisionAndThePublishReachesEveryDisplay() = runBlocking {
        withTimeout(20_000L) {
            val once = AtomicBoolean(true)
            WatchSnapshotStore.saveStepHookForTest = { step, after ->
                if (step == WatchSnapshotStore.SaveStep.Decided && !after && once.compareAndSet(true, false)) {
                    val _ = WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null))
                }
                true
            }
            assertTrue(WatchSnapshotStore.save(context, before))
            WatchSnapshotStore.saveStepHookForTest = null
            assertFalse("the notice text", noticed.any(::titled))
            assertFalse("the tile", titled(WatchSnapshotStore.getSnapshot(context)))
            until("the hiding is written") { !WatchTitlesHiddenUpTo.owesWrite() }
            (files.values.filterIsInstance<SplitPreferences>()).forEach(SplitPreferences::restart)
            WatchSnapshotStoreAccess.forget()
            WatchSnapshotStore.loadPersisted(context)
            assertFalse("a reload", titled(WatchSnapshotStore.observe().value))
        }
    }

    /** A write of the lock's state that is not taken stays owed, and the store's next work writes it. */
    @Test fun aCutoffWriteNotTakenIsWrittenByTheNextWork() = runBlocking {
        withTimeout(20_000L) {
            val titles = SplitPreferences { if (it == 0) SplitPreferences.Outcome.FAIL else SplitPreferences.Outcome.WRITE }
            WatchPreferences.forTest = { name -> if (name == "futacha_watch_titles_hidden") titles else files.getOrPut(name) { SplitPreferences() } }
            WatchSnapshotStoreAccess.forget()
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null)).join()
            assertTrue("the hiding is written by the next work", titles.onDisk().containsKey("up_to_phone_millis"))
            assertFalse(WatchTitlesHiddenUpTo.owesWrite())
        }
    }

    /**
     * A read of the state that fails hides everything, and is read again: a real unlock then shows the titles, with no
     * restart. The lock was told in an earlier process (its order is on disk only), so only a read that succeeds can
     * know it: one failed read kept as read hid every later history by the clock until a restart.
     */
    @Test fun aFailedReadIsReadAgainAndAnUnlockWorksWithoutARestart() = runBlocking {
        withTimeout(20_000L) {
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order(5))).join()
            val stored = files.getValue("futacha_watch_titles_hidden") as SplitPreferences
            assertTrue("the lock is on disk", stored.onDisk().containsKey("up_to_phone_millis"))
            // A later process whose first reads of the state fail.
            files.values.filterIsInstance<SplitPreferences>().forEach(SplitPreferences::restart)
            val failing = AtomicBoolean(true)
            val unreadable = object : SharedPreferences by stored {
                override fun getLong(key: String, defValue: Long): Long =
                    if (failing.get()) throw ClassCastException("damaged") else stored.getLong(key, defValue)
            }
            files["futacha_watch_titles_hidden"] = unreadable
            WatchSnapshotStoreAccess.forget()
            val _ = WatchSnapshotStore.save(context, snapshot(g, "ロック前のスレ", sequence = 4))
            assertFalse("unknown hides", titled(WatchSnapshotStore.observe().value))
            failing.set(false)
            // Made after the lock on disk: a failed read kept as read would hide it (and every later one) until a restart.
            assertTrue(WatchSnapshotStore.save(context, snapshot(g + 1_000L, "ロック後のスレ", sequence = 6)))
            assertEquals(listOf("ロック後のスレ"), WatchSnapshotStore.observe().value?.threads?.map { it.title })
        }
    }

    /** A word with no order at 120, then a late ordered word of an earlier lock at 90: a history at 100 stays hidden. */
    @Test fun aLateOrderedWordOfAnEarlierLockDoesNotTurnTheComparisonBackOn() = runBlocking {
        withTimeout(20_000L) {
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 120_000L, order = null)).join()
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 90_000L, order(5))).join()
            val _ = WatchSnapshotStore.save(context, snapshot(g + 100_000L, "間のスレ", sequence = 6))
            assertFalse("a history between the two locks shows its titles", titled(WatchSnapshotStore.observe().value))
            // In a later process too.
            files.values.filterIsInstance<SplitPreferences>().forEach(SplitPreferences::restart)
            WatchSnapshotStoreAccess.forget()
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 90_000L, order(5))).join()
            val _ = WatchSnapshotStore.save(context, snapshot(g + 100_000L, "間のスレ", sequence = 6))
            assertFalse("after a restart", titled(WatchSnapshotStore.observe().value))
            // An ordered word made later by the phone clock turns it on again, and a history after it shows.
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 130_000L, order(7))).join()
            assertTrue(WatchSnapshotStore.save(context, snapshot(g + 131_000L, "解除後のスレ", sequence = 8)))
            assertEquals(listOf("解除後のスレ"), WatchSnapshotStore.observe().value?.threads?.map { it.title })
        }
    }

    /**
     * The phone's clock was ahead and set back: an alert detected at 101 before the correction arrives after a lock at 100
     * made after it. Placed by the phone's order, it stays count-only; one detected after the lock was taken off shows.
     */
    @Test fun anAlertIsPlacedByThePhonesOrderNotItsClock() = runBlocking {
        withTimeout(20_000L) {
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 100L, order(5))).join()
            suspend fun hidden(at: Long, made: WatchReadAloudOrder?) = withContext(Dispatchers.IO) { WatchTitlesHiddenUpTo.hidden(context, at, made) }
            assertTrue("detected before the lock, dated after it", hidden(g + 101L, order(5)))
            assertTrue(hidden(g + 101L, order(4)))
            assertFalse("detected after the lock, dated before it", hidden(g + 99L, order(6)))
            // An older phone sends no order: the clock decides as before.
            assertFalse(hidden(g + 101L, null))
            assertTrue(hidden(g + 100L, null))
        }
    }

    /** Unread replies, the lock, the row chosen on the watch, the lock taken off: the replies are still new. */
    @Test fun openingAThreadUnderTheLockMarksNothingRead() = runBlocking {
        withTimeout(20_000L) {
            assertTrue(WatchSnapshotStore.save(context, snapshot(g, "未読のスレ", sequence = 5, newReplies = 2)))
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order(5))).join()
            val chosen = WatchSnapshotStore.observe().value!!.threads.single()
            // As the navigation does on a row chosen.
            if (marksReadWhenOpened(chosen)) WatchSnapshotStore.markThreadRead(context, chosen.boardUrl, chosen.threadId, chosen.replyCount)
            assertTrue(WatchSnapshotStore.save(context, snapshot(g + 1_000L, "未読のスレ", sequence = 6, newReplies = 2)))
            val after = WatchSnapshotStore.observe().value!!.threads.single()
            assertEquals("ロック後のスレ名", "未読のスレ", after.title)
            assertEquals("the new replies after the lock was taken off", 2, after.newReplyCount)
            assertTrue("with titles shown, opening marks read", marksReadWhenOpened(after))
        }
    }

    private companion object {
        const val SESSION = 41L
        const val SESSION_ORDER = 7_000L
    }
}
