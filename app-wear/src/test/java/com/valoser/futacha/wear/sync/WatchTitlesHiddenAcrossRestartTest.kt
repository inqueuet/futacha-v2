package com.valoser.futacha.wear.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.testing.SplitPreferences.Outcome
import com.valoser.futacha.shared.watch.WATCH_LOCKED_THREAD_TITLE
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.WatchTitlesHiddenWord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The phone says its app lock is set; then the watch's process ends, and the history the phone made before the lock
 * comes in again: from the listener (sent again), from the Data Layer item read back when the watch app opens (the
 * phone in another mode sends no new one), or from the store's own file; an older one may arrive late too. Each commit
 * of the lock's word is made to fail (the memory takes it, the disk does not) or to lose its answer.
 *
 * What the watch promises: after the phone's word, nothing it shows (the app, the tile, the read-aloud notice read what
 * the store publishes) carries a thread title, in this process or a later one. A history the phone made after the lock
 * was taken off shows its titles.
 *
 * Before, the cutoff was kept in memory only: a new process took the same history back with its titles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchTitlesHiddenAcrossRestartTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val g = System.currentTimeMillis() - 60_000L
    private var commits = 0
    private var decide: (Int) -> Outcome = { Outcome.WRITE }
    private val files = mutableMapOf<String, SplitPreferences>()
    private val published = CopyOnWriteArrayList<WatchSnapshot?>()
    private var watching: CoroutineScope? = null

    private fun snapshot(generatedAt: Long, title: String) = WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = listOf(WatchBoard("may-b", "may/b", "二次元", "https://may.2chan.net/b/", false)),
        threads = listOf(
            WatchThreadSummary("123", "may-b", "may/b", "https://may.2chan.net/b/", title, null, 10, 8, 2, 0L, false, emptyList(), null)
        ),
        watchWords = emptyList(),
        unreadTotal = 2,
        watchMatchTotal = 0,
    )

    private val before = snapshot(g, "ロック前のスレ")

    private enum class Way { Listener, ReadBack, StoredLoad, OlderSent }

    private suspend fun comeIn(way: Way) {
        when (way) {
            Way.Listener -> { val _ = WatchSnapshotStore.saveEncoded(context, Json.encodeToString(WatchSnapshot.serializer(), before)) }
            Way.ReadBack -> { val _ = WatchSnapshotStore.save(context, before) }
            Way.StoredLoad -> Unit
            Way.OlderSent -> { val _ = WatchSnapshotStore.save(context, snapshot(g - 1_000L, "もっと前のスレ")) }
        }
        WatchSnapshotStore.loadPersisted(context)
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

    private fun titled(snapshot: WatchSnapshot?) = snapshot?.threads.orEmpty().any { it.title != WATCH_LOCKED_THREAD_TITLE }

    @Test fun noTitleComesBackAfterTheLockWhicheverWayTheHistoryComesIn() = runBlocking {
        val made = mutableMapOf<Outcome, Int>()
        // The clean run first: how many commits the lock's word makes.
        assertTrue(WatchSnapshotStore.save(context, before))
        val first = commits
        WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null)).join()
        val count = commits - first
        assertTrue("the lock's word commits something", count > 0)
        val faults = listOf<Pair<Int, Outcome>?>(null) + (0 until count).flatMap { k -> listOf(k to Outcome.FAIL, k to Outcome.LOST) }
        for (way in Way.entries) for (fault in faults) {
            val where = "$way, ${fault?.let { "${it.second} at commit ${it.first}" } ?: "no fault"}"
            install()
            assertTrue(WatchSnapshotStore.save(context, before))
            assertTrue("$where: titles before the lock", titled(WatchSnapshotStore.observe().value))
            val base = commits
            decide = { n -> if (fault != null && n - base == fault.first) fault.second else Outcome.WRITE }
            published.clear()
            WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null)).join()
            fault?.let { made.merge(it.second, files.values.sumOf { prefs -> prefs.made[it.second] ?: 0 }, Int::plus) }
            decide = { Outcome.WRITE }
            newProcess()
            comeIn(way)
            assertTrue("$where: something is shown", published.any { it != null })
            assertEquals("$where: shown with titles after the lock", emptyList<WatchSnapshot?>(), published.filter(::titled))
        }
        for (outcome in listOf(Outcome.FAIL, Outcome.LOST)) assertTrue("$outcome was never made", (made[outcome] ?: 0) > 0)
    }

    /**
     * Two commits of the lock's word failing in the same run. In this process nothing shows a title. After its end the
     * titles may be there again only when neither the cutoff nor the history without titles reached the disk, and only
     * until the phone says its word again, which hides them.
     */
    @Test fun twoFailedCommitsOfTheLocksWordShowATitleAtMostUntilThePhoneSaysItAgain() = runBlocking {
        assertTrue(WatchSnapshotStore.save(context, before))
        val first = commits
        WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null)).join()
        val count = commits - first
        assertTrue("the lock's word makes two commits or more: $count", count >= 2)
        var bothFailed = 0
        for (k1 in 0 until count) for (k2 in k1 + 1 until count) {
            for (o1 in listOf(Outcome.FAIL, Outcome.LOST)) for (o2 in listOf(Outcome.FAIL, Outcome.LOST)) {
                val where = "$o1 at commit $k1 and $o2 at commit $k2"
                install()
                assertTrue(WatchSnapshotStore.save(context, before))
                val base = commits
                decide = { n -> when (n - base) { k1 -> o1; k2 -> o2; else -> Outcome.WRITE } }
                WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null)).join()
                assertEquals("$where: shown with titles in the process told of the lock", false, titled(WatchSnapshotStore.observe().value))
                val fails = files.values.sumOf { it.made[Outcome.FAIL] ?: 0 }
                assertEquals("$where: both were made", 2, files.values.sumOf { (it.made[Outcome.FAIL] ?: 0) + (it.made[Outcome.LOST] ?: 0) })
                decide = { Outcome.WRITE }
                newProcess()
                WatchSnapshotStore.loadPersisted(context)
                val shown = WatchSnapshotStore.observe().value
                assertTrue("$where: something is shown", shown != null)
                if (fails < 2) assertEquals("$where: one of the two reached the disk, and titles are shown", false, titled(shown))
                else bothFailed++
                WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null)).join()
                assertEquals("$where: titles after the phone said it again", false, titled(WatchSnapshotStore.observe().value))
                newProcess()
                WatchSnapshotStore.loadPersisted(context)
                assertEquals("$where: titles in the process after that", false, titled(WatchSnapshotStore.observe().value))
            }
        }
        assertTrue("some run failed both", bothFailed > 0)
    }

    /** Nothing was read yet when the word came (a process just started): the history is shown without titles even so. */
    @Test fun aWordBeforeTheHistoryWasReadShowsItWithoutTitlesThoughNothingCanBeWritten() = runBlocking {
        assertTrue(WatchSnapshotStore.save(context, before))
        newProcess()
        assertEquals("nothing is shown before the word", null, WatchSnapshotStore.observe().value)
        decide = { Outcome.FAIL }
        WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null)).join()
        val shown = WatchSnapshotStore.observe().value
        assertTrue("some write was refused", files.values.sumOf { it.made[Outcome.FAIL] ?: 0 } > 0)
        assertEquals(listOf(WATCH_LOCKED_THREAD_TITLE), shown?.threads?.map { it.title })
    }

    @Test fun aHistoryMadeAfterTheLockWasTakenOffShowsItsTitles() = runBlocking {
        assertTrue(WatchSnapshotStore.save(context, before))
        WatchSnapshotStore.hideTitlesUpTo(context, WatchTitlesHiddenWord(g + 500L, order = null)).join()
        newProcess()
        WatchSnapshotStore.loadPersisted(context)
        assertTrue(WatchSnapshotStore.save(context, snapshot(g + 1_000L, "ロック後のスレ")))
        assertEquals(listOf("ロック後のスレ"), WatchSnapshotStore.observe().value?.threads?.map { it.title })
    }

    /** A cutoff that cannot be read hides everything: unknown is never taken for "no lock". */
    @Test fun aCutoffThatCannotBeReadHidesEverything() = runBlocking {
        val unreadable = object : SharedPreferences by SplitPreferences() {
            override fun getLong(key: String, defValue: Long): Long = throw ClassCastException("damaged")
        }
        WatchPreferences.forTest = { name ->
            if (name == "futacha_watch_titles_hidden") unreadable else files.getOrPut(name) { SplitPreferences() }
        }
        WatchSnapshotStoreAccess.forget()
        val _ = WatchSnapshotStore.save(context, before)
        assertEquals(false, titled(WatchSnapshotStore.observe().value))
    }
}
