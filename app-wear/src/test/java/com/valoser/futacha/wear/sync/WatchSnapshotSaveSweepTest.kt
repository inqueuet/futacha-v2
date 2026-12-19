package com.valoser.futacha.wear.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer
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
 * Every step of the watch's three ways to save (a whole snapshot, a read-aloud-only change, marking a thread read)
 * against every fault: a commit that answers false, one that throws, a commit made whose answer is lost, the caller
 * cancelled, and the process killed there (the files as they were at that moment, read by a new process). After each,
 * what the store shows equals what a new process reads, the counts agree with the stored ones, a save that says it saved
 * is what a new process reads, and one that says it did not left what was there. A commit whose answer was lost is not
 * known to be written: it is neither said saved nor shown (WatchSnapshotMemoryOnlySweepTest has the failures that leave
 * the memory ahead of the disk). Then the phone's next snapshot is
 * taken and all of it agrees again.
 *
 * The whole-snapshot save is tried after a later snapshot and after one of the same time (marking read, or the phone's
 * next one): the read-aloud statuses saved apart name their snapshot by its time alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchSnapshotSaveSweepTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences("futacha_watch_snapshot", Context.MODE_PRIVATE)
    private val readAloudPrefs get() = context.getSharedPreferences("futacha_watch_read_aloud", Context.MODE_PRIVATE)
    private val now = System.currentTimeMillis()
    private val g = now - 60_000L

    private fun status(index: Int) = WatchReadAloudStatus(
        "may-b", "https://may.2chan.net/b/", "123", WatchReadAloudPlaybackState.Speaking, "$index", index, 10, g + index
    )

    private fun snapshot(generatedAt: Long, title: String = "スレ", reading: WatchReadAloudStatus? = null, replies: Int = 10) = WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = listOf(WatchBoard("may-b", "may/b", "二次元", "https://may.2chan.net/b/", false)),
        threads = listOf(
            WatchThreadSummary("123", "may-b", "may/b", "https://may.2chan.net/b/", title, null, replies, 8, replies - 8, 0L, false, emptyList(), reading)
        ),
        watchWords = emptyList(),
        unreadTotal = replies - 8,
        watchMatchTotal = 0,
    )

    private enum class Entry { WholeSnapshot, ReadAloudOnly, MarkRead }

    private class Scenario(val name: String, val entry: Entry, val run: suspend () -> Boolean)

    /** What every scenario starts from: a stored snapshot with read-aloud statuses saved apart for it. */
    private suspend fun start() {
        assertTrue(WatchSnapshotStore.save(context, snapshot(g)))
        assertTrue(WatchSnapshotStore.save(context, snapshot(g, reading = status(1))))
        assertTrue("the statuses are kept apart", readAloudPrefs.contains("read_aloud_overlay_json"))
    }

    private val scenarios = listOf(
        Scenario("a later snapshot", Entry.WholeSnapshot) {
            WatchSnapshotStore.save(context, snapshot(g + 1_000L, title = "次", reading = status(2)))
        },
        Scenario("a snapshot of the same time", Entry.WholeSnapshot) {
            WatchSnapshotStore.save(context, snapshot(g, title = "同じ時刻の次", reading = status(3)))
        },
        Scenario("a read-aloud-only change", Entry.ReadAloudOnly) {
            WatchSnapshotStore.save(context, snapshot(g, reading = status(4)))
        },
        Scenario("marking the thread read", Entry.MarkRead) {
            WatchSnapshotStore.markThreadRead(context, "https://may.2chan.net/b/", "123", Int.MAX_VALUE)
            true
        },
    )

    private enum class Fault { AnswersFalse, Throws, AnswerLost, CallerCancelled, Killed }

    private data class Point(val step: WatchSnapshotStore.SaveStep, val after: Boolean)

    private val commits = setOf(
        WatchSnapshotStore.SaveStep.OrderWrite,
        WatchSnapshotStore.SaveStep.ReadAloudWrite, WatchSnapshotStore.SaveStep.OverlayCopy, WatchSnapshotStore.SaveStep.OverlayClear,
        WatchSnapshotStore.SaveStep.SnapshotWrite, WatchSnapshotStore.SaveStep.OverlayCleanup,
    )

    /** The faults that can happen at [point]: a commit's answer only around a commit, a lost answer only after one. */
    private fun faultsAt(point: Point): List<Fault> = when {
        point.step in commits && !point.after -> listOf(Fault.AnswersFalse, Fault.Throws, Fault.CallerCancelled, Fault.Killed)
        point.step in commits -> listOf(Fault.AnswerLost, Fault.CallerCancelled, Fault.Killed)
        point.step == WatchSnapshotStore.SaveStep.Decided -> listOf(Fault.Throws, Fault.CallerCancelled, Fault.Killed)
        else -> listOf(Fault.CallerCancelled, Fault.Killed)
    }

    @Before fun reset() {
        WatchSnapshotStore.saveStepHookForTest = null
        forgetMemory()
        prefs.edit().clear().commit()
        readAloudPrefs.edit().clear().commit()
        context.getSharedPreferences("futacha_watch_read_aloud_order", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() {
        WatchSnapshotStore.saveStepHookForTest = null
    }

    /** As a new process: nothing in memory. */
    private fun forgetMemory() = WatchSnapshotStoreAccess.forget()

    private fun shown(): WatchSnapshot? = WatchSnapshotStore.observe().value

    private fun rememberedBaselines(): Any? =
        WatchSnapshotStore::class.java.getDeclaredField("newReplyBaselines").apply { isAccessible = true }.get(WatchSnapshotStore)

    private class Files(val snapshot: Map<String, *>, val readAloud: Map<String, *>)

    private fun files() = Files(HashMap(prefs.all), HashMap(readAloudPrefs.all))

    private fun put(target: SharedPreferences, values: Map<String, *>) {
        val edit = target.edit().clear()
        values.forEach { (key, value) ->
            when (value) {
                is String -> edit.putString(key, value)
                is Long -> edit.putLong(key, value)
                else -> error("unexpected $key")
            }
        }
        check(edit.commit())
    }

    /** What a new process reads from [files] (the files are left as they are). */
    private suspend fun readByANewProcess(files: Files = files()): WatchSnapshot? {
        val kept = files()
        val shownBefore = shown()
        put(prefs, files.snapshot); put(readAloudPrefs, files.readAloud)
        forgetMemory()
        WatchSnapshotStore.loadPersisted(context)
        val read = shown()
        put(prefs, kept.snapshot); put(readAloudPrefs, kept.readAloud)
        forgetMemory()
        if (shownBefore != null) WatchSnapshotStore.loadPersisted(context)
        return read
    }

    /** Waits until every piece of work queued before has ended (a mark of a thread that is not there changes nothing). */
    private suspend fun drain() = WatchSnapshotStore.markThreadRead(context, "https://none.invalid/", "0", 0)

    @Test fun everyStepOfEveryWayToSaveAgainstEveryFaultLeavesWhatIsShownAndStoredAgreeing() = runBlocking {
        val injected = mutableMapOf<Entry, Int>()
        val kinds = mutableSetOf<Fault>()
        scenarios.forEach { scenario ->
            // The clean run: its steps, what was there and what it leaves.
            reset(); start()
            val before = readByANewProcess()
            val trace = mutableListOf<Point>()
            WatchSnapshotStore.saveStepHookForTest = { step, after -> trace += Point(step, after); true }
            assertTrue("${scenario.name}: saves", scenario.run())
            WatchSnapshotStore.saveStepHookForTest = null
            val shownAfter = shown()
            val after = readByANewProcess()
            assertEquals("${scenario.name}: shown as read", after, shownAfter)
            assertNotEquals("${scenario.name}: changes something", before, after)
            trace.distinct().forEach { point ->
                faultsAt(point).forEach { fault ->
                    reset(); start()
                    assertEquals(before, shown())
                    var killedFiles: Files? = null
                    var caller: Job? = null
                    var made = false
                    WatchSnapshotStore.saveStepHookForTest = hook@{ step, isAfter ->
                        if (made || Point(step, isAfter) != point) return@hook true
                        made = true
                        when (fault) {
                            Fault.AnswersFalse, Fault.AnswerLost -> false
                            Fault.Throws -> throw IllegalStateException("fault at $point")
                            Fault.CallerCancelled -> { caller?.cancel(); true }
                            Fault.Killed -> { killedFiles = files(); true }
                        }
                    }
                    val call = async(Dispatchers.IO, start = CoroutineStart.LAZY) { scenario.run() }
                    caller = call
                    val said = runCatching { withTimeout(10_000) { call.await() } }.getOrNull()
                    drain()
                    WatchSnapshotStore.saveStepHookForTest = null
                    val where = "${scenario.name}, $fault at $point"
                    assertTrue("$where: the fault was made", made)
                    injected.merge(scenario.entry, 1, Int::plus); kinds += fault
                    if (fault == Fault.Killed) {
                        // The process ends there: the files as they were then, and a new process starts on them.
                        val files = checkNotNull(killedFiles)
                        put(prefs, files.snapshot); put(readAloudPrefs, files.readAloud)
                        forgetMemory(); WatchSnapshotStore.loadPersisted(context)
                        val read = shown()
                        assertTrue("$where: a new process reads what was there or what was saved: $read", read == before || read == after)
                    } else {
                        val shownNow = shown()
                        val countsNow = rememberedBaselines()
                        val stored = storedBaselines()
                        val read = readByANewProcess()
                        if (fault == Fault.AnswerLost && shownNow == before) {
                            // Written, but its answer lost: not known to be on disk, so neither said saved nor shown; the
                            // next save (the phone's resend, or its next snapshot) brings both together, checked below.
                            assertTrue("$where: not said saved", said != true || scenario.entry == Entry.MarkRead)
                        } else {
                            assertEquals("$where: shown is what a new process reads", read, shownNow)
                            assertEquals("$where: the counts remembered are the stored ones", stored, countsNow)
                        }
                        when {
                            said == true && scenario.entry != Entry.MarkRead -> assertEquals("$where: said saved", after, read)
                            said == false && fault != Fault.AnswerLost -> assertEquals("$where: said not saved", before, read)
                        }
                        assertTrue("$where: what was there or what was saved: $read", read == before || read == after)
                    }
                    // The phone's next snapshot: taken, and all agrees.
                    assertTrue("$where: the next snapshot", WatchSnapshotStore.save(context, snapshot(g + 5_000L, title = "その次")))
                    val shownNext = shown()
                    val countsNext = rememberedBaselines()
                    assertEquals("$where: its counts", storedBaselines(), countsNext)
                    assertEquals("$where: after the next snapshot", readByANewProcess(), shownNext)
                }
            }
        }
        Entry.entries.forEach { assertTrue("faults made in $it: $injected", (injected[it] ?: 0) > 0) }
        assertEquals("every kind of fault was made", Fault.entries.toSet(), kinds)
    }

    /**
     * A failure of what shows the snapshot (the notice, the tile, the complication) at every way to save leaves the save
     * saved and acknowledged, and what a new process reads (2026-12-15: before, the failure was thrown to the save).
     */
    @Test fun aDisplayThatFailsNeverUndoesASave() = runBlocking {
        val kept = WatchSnapshotStore.displays
        var made = 0
        try {
            listOf("notice", "tile", "complication").forEach { failing ->
                scenarios.forEach { scenario ->
                    reset(); start()
                    WatchSnapshotStore.displays = WatchDisplays(kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined), targets = object : WatchDisplays.Targets {
                        override fun notice(context: Context, snapshot: WatchSnapshot) = fail("notice")
                        override fun tile(context: Context) = fail("tile")
                        override fun complication(context: Context) = fail("complication")
                        fun fail(what: String) { if (what == failing) { made++; throw IllegalStateException("$what refused") } }
                    })
                    val where = "${scenario.name}, the $failing failing"
                    assertTrue("$where: saved", scenario.run())
                    assertEquals("$where: shown is what a new process reads", readByANewProcess(), shown())
                }
            }
            // The acknowledged path: the encoded save answers true for the phone's acknowledgement.
            reset(); start()
            val encoded = kotlinx.serialization.json.Json.encodeToString(WatchSnapshot.serializer(), snapshot(g + 9_000L, title = "確認"))
            assertTrue("acknowledged", WatchSnapshotStore.saveEncoded(context, encoded))
        } finally {
            WatchSnapshotStore.displays = kept
        }
        assertTrue("display faults made: $made", made >= 6)
    }

    private fun storedBaselines(): Any? = prefs.getString("new_reply_baselines_json", null)?.let {
        kotlinx.serialization.json.Json.decodeFromString(
            kotlinx.serialization.builtins.MapSerializer(String.serializer(), WatchNewReplyBaseline.serializer()), it
        )
    } ?: emptyMap<String, WatchNewReplyBaseline>()
}
