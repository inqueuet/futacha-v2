@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.createFileSystem
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12-S0 (design 8-5): the storage speed baseline, before Room. Numbers only, no thresholds; compared before and after
 * each Room batch on the same image. Lines go to logcat under "Phase12Storage" and to the runner's output.
 *
 * Two sizes: normal (boards 20, history 300, saved 100, tabs 10, compat preferences 300) by default, and near the
 * limits with `-e futacha.storageSize large` (history and saved 19,990: their caps are 20,000 and the 10 measured adds
 * must fit; tabs 990 = the shared tab limit's maximum,
 * compat preferences 4,096). Each operation runs 10 times; median, min and max.
 *
 * Seeding uses the bulk writes (setHistory, saveIndex, addTabsIfAbsent, savePreferences); one at a time would rewrite
 * the whole index each time. The compat store and the saved-thread folder are this test's own; the app's history and
 * one app setting are used for real (DataStore and the history files) and put back afterwards. The first-screen time
 * is not here: it is measured on the measure-key release (design 8-5).
 */
class StorageSpeedBaselineInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as FutachaApplication
    private val large = InstrumentationRegistry.getArguments().getString("futacha.storageSize") == "large"
    private val size = if (large) "large" else "normal"
    private val historyCount = if (large) 19_990 else 300
    private val savedCount = if (large) 19_990 else 100
    private val tabCount = if (large) 990 else 10
    private val preferenceCount = if (large) 4_096 else 300
    private val database = "phase12_speed.db"
    private val savedBase = "phase12-speed-saved"
    private val fs by lazy { createFileSystem(context) }
    private var compat: AndroidCompatibilityStore? = null

    @After fun cleanup() = runBlocking<Unit> {
        compat?.closeForTest()
        context.deleteDatabase(database)
        val _ = fs.deleteRecursively(savedBase)
    }

    private fun report(name: String, values: List<Double>, extra: String = "") {
        val sorted = values.sorted()
        val line = "$size $name n=${values.size} median=${"%.2f".format(sorted[sorted.size / 2])}ms " +
            "min=${"%.2f".format(sorted.first())}ms max=${"%.2f".format(sorted.last())}ms $extra".trim()
        Log.i("Phase12Storage", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "Phase12Storage $line\n") })
    }

    private inline fun measure(name: String, extra: String = "", block: (Int) -> Unit) {
        val times = (0 until 10).map { i ->
            val started = SystemClock.elapsedRealtimeNanos()
            block(i)
            (SystemClock.elapsedRealtimeNanos() - started) / 1e6
        }
        report(name, times, extra)
    }

    private fun history(i: Int) = ThreadHistoryEntry(
        threadId = "${100_000 + i}", boardId = "b", title = "スレ $i 🐱", titleImageUrl = "", boardName = "虹裏",
        boardUrl = "https://may.2chan.net/b/", lastVisitedEpochMillis = 1_790_000_000_000L - i, replyCount = i % 1000,
    )

    private fun boards() = (listOf("may", "img", "dat", "jun").flatMap { host -> listOf("b", "27", "id", "26", "e").map { host to it } })
        .take(20).mapIndexed { i, (host, dir) -> BoardSummary("$host-$dir", "板$i", "検証", "https://$host.2chan.net/$dir/", "") }

    /** One setting in the app's DataStore: set, then read back (alternating so each write changes the value). */
    @Test fun appSetting() = runBlocking {
        val store = app.appStateStore
        val original = store.catalogGridColumns.first()
        try {
            measure("setting.setAndRead") { i ->
                val value = if (i % 2 == 0) 4 else 5
                runBlocking { store.setCatalogGridColumns(value); assertEquals(value, store.catalogGridColumns.first()) }
            }
        } finally {
            store.setCatalogGridColumns(original)
        }
    }

    /** The app's history (DataStore + history files): add one, delete one, list, and what the screen receives. */
    @Test fun history() = runBlocking {
        val store = app.appStateStore
        val original = store.readHistory()
        try {
            val seeded = (0 until historyCount).map(::history)
            val seedStarted = SystemClock.elapsedRealtime()
            store.setHistory(seeded)
            report("history.seed", listOf((SystemClock.elapsedRealtime() - seedStarted).toDouble()), "entries=$historyCount")
            assertEquals(historyCount, store.readHistory().size)
            measure("history.add") { i -> runBlocking { history(historyCount + i).let { e -> store.prependOrReplaceHistoryEntry(e, store.askHistoryOpen(e.threadId, e.boardId, e.boardUrl)) } } }
            measure("history.delete") { i -> runBlocking { store.removeHistoryEntry(history(historyCount + i)) } }
            measure("history.list", "entries=$historyCount") { runBlocking { assertEquals(historyCount, store.readHistory().size) } }

            // What the screen collects after one background write: emissions and the size of each list.
            val received = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, Int>>()
            val scope = CoroutineScope(Dispatchers.Default)
            scope.launch { store.observedHistory.collect { received += SystemClock.elapsedRealtimeNanos() to it.size } }
            withTimeout(10_000) { while (received.isEmpty()) kotlinx.coroutines.delay(10) }
            val flowTimes = mutableListOf<Double>(); var emissions = 0; var listSize = 0
            for (i in 0 until 10) {
                val before = received.size
                val started = SystemClock.elapsedRealtimeNanos()
                store.upsertHistoryEntry(history(i).copy(replyCount = 5_000 + i))
                withTimeout(10_000) { while (received.size == before) kotlinx.coroutines.delay(1) }
                kotlinx.coroutines.delay(300) // late extra emissions count too
                flowTimes += (received[before].first - started) / 1e6
                emissions += received.size - before
                listSize = received.last().second
            }
            scope.cancel()
            report("history.flowAfterOneWrite", flowTimes, "emissionsPerWrite=${"%.1f".format(emissions / 10.0)} entriesPerEmission=$listSize")
        } finally {
            store.setHistory(original)
        }
    }

    /** The saved-thread index (this test's own folder): add one, remove one. */
    @Test fun savedThreadIndex() = runBlocking {
        val repository = SavedThreadRepository(fs, baseDirectory = savedBase)
        fun saved(i: Int) = SavedThread(threadId = "${200_000 + i}", boardId = "b", boardName = "虹裏", title = "保存 $i",
            storageId = "b-${200_000 + i}", thumbnailPath = null, savedAt = 1_790_000_000_000L - i, postCount = 100,
            imageCount = 10, videoCount = 0, totalSize = 1_000_000L, status = SaveStatus.COMPLETED)
        val threads = (0 until savedCount).map(::saved)
        val seedStarted = SystemClock.elapsedRealtime()
        repository.saveIndex(SavedThreadIndex(threads, threads.sumOf { it.totalSize }, 1_790_000_000_000L)).getOrThrow()
        withContextBatch {
            threads.forEach { fs.writeBytes("$savedBase/${it.storageId}/metadata.json", "{\"threadId\":\"${it.threadId}\"}".encodeToByteArray()).getOrThrow() }
        }
        report("saved.seed", listOf((SystemClock.elapsedRealtime() - seedStarted).toDouble()), "threads=$savedCount")
        measure("saved.indexAdd", "threads=$savedCount") { i -> runBlocking { repository.addThreadToIndex(saved(savedCount + i), startedAtMillis = Long.MAX_VALUE).getOrThrow() } }
        measure("saved.indexRemove", "threads=$savedCount") { i -> runBlocking { repository.removeThreadFromIndex(saved(savedCount + i).threadId, "b").getOrThrow() } }
        assertEquals(savedCount, repository.loadIndex().threads.size)
    }

    private suspend fun withContextBatch(block: suspend () -> Unit) = kotlinx.coroutines.withContext(fs.saveBatchContext()) { block() }

    /** The compatibility store (this test's own file): one preference row, and the thread and catalog reads and writes. */
    @Test fun compatibilityStore() = runBlocking {
        context.deleteDatabase(database)
        val store = AndroidCompatibilityStore(context, databaseName = database).also { compat = it }
        store.initialize()
        val boards = boards()
        val importedBoards = store.importModernBoards(boards)
        val board = boards.first()
        val boardKey = compatBoardKey(board.url)
        store.savePreferences((0 until preferenceCount).associate { "compat.phase12.seed.$it" to "\"値$it\"" })
        store.savePreference("compat.shared.tabLimit", "990")
        val tabs = (0 until tabCount).map { i ->
            val url = "${board.url}res/${300_000 + i}.htm"
            ClassicTab(key = compatTabKey(url), canonicalUrl = url, originalUrl = url, boardKey = boardKey, boardName = board.name,
                threadNo = "${300_000 + i}", title = "タブ $i", insertedAtEpochMillis = 1_790_000_000_000L - i,
                contentUpdatedAtEpochMillis = 1_790_000_000_000L - i)
        }
        val added = store.addTabsIfAbsent(tabs, emptyMap())
        assertTrue("tabs added: $added", added > 0)
        val sizes = "boards=$importedBoards tabs=$added preferences=$preferenceCount"

        measure("compat.preferenceWrite", sizes) { i -> runBlocking { store.savePreference("compat.phase12.speed", "\"$i\"") } }

        val posts = (0 until 100).map { ClassicPostSnapshot(position = it, postNo = "${400_000 + it}", timestamp = "26/12/04(金)12:00:00",
            messageHtml = "本文 $it<br>" + "テキスト".repeat(20)) }
        val tab = tabs.first()
        measure("compat.threadSnapshotWrite100posts", sizes) { i ->
            runBlocking { assertTrue(store.saveThreadSnapshotCountingPosts(ClassicThreadSnapshot(tab.key, revision = i + 1L, fetchedAtEpochMillis = 1_790_000_000_000L + i, posts = posts))) }
        }
        measure("compat.threadSnapshotRead100posts", sizes) { runBlocking { assertEquals(100, store.loadThreadSnapshot(tab.key)?.posts?.size) } }
        val items = (0 until 200).map { CatalogItem(id = "${500_000 + it}", threadUrl = "${board.url}res/${500_000 + it}.htm",
            title = "カタログ $it", thumbnailUrl = null, fullImageUrl = null, replyCount = it) }
        measure("compat.catalogSnapshotWrite200items", sizes) { i ->
            runBlocking { assertTrue(store.saveCatalogSnapshot(ClassicCatalogSnapshot(boardKey, ClassicCatalogSort.CATALOG, revision = i + 1L,
                fetchedAtEpochMillis = 1_790_000_000_000L + i, items = items)).isSaved()) }
        }
        measure("compat.catalogSnapshotRead200items", sizes) {
            runBlocking { assertEquals(200, store.loadCatalogSnapshot(boardKey, ClassicCatalogSort.CATALOG)?.items?.size) }
        }
    }
}
