package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.CLASSIC_WATCH_EXTERNAL_KEY
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWatchMatch
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.classic.found
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The patrol results every mode shows ([PatrolResults]) and the deletes made from them. Each test is one way a delete
 * reached more, or other, than what the person saw, or a list showed what was no longer so.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PatrolResultsTest {
    private val preferences = MutableStateFlow<Map<String, String>>(emptyMap())
    private val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, args ->
        when (method.name) {
            "getPreferences" -> preferences
            "savePreference" -> { preferences.value += (args[0] as String to args[1] as String); Unit }
            "savePreferences" -> {
                @Suppress("UNCHECKED_CAST")
                val values = args[0] as Map<String, String?>
                preferences.value = preferences.value.toMutableMap().apply {
                    values.forEach { (key, value) -> if (value == null) remove(key) else put(key, value) }
                }
                Unit
            }
            "hashCode" -> 1
            "equals" -> false
            "toString" -> "store"
            else -> error("Unexpected store call: ${method.name}")
        }
    } as ClassicStore

    private fun match(id: Int, at: Long, word: String = "猫") = ClassicWatchMatch(
        ClassicHistoryEntry("https://may.2chan.net/b/res/$id.htm", "https://may.2chan.net/b/res/$id.htm",
            "may-b", "may", "$id", "猫のスレ$id", replyCount = id, contentUpdatedAtEpochMillis = at),
        isNew = false, words = listOf(word)
    )

    /** にじろぐ: shows at most 100 rows of its table, answers each delete with the count of rows it removed. */
    private class Nijilog(keys: List<String>) : ToshiakiExternalWatcher {
        var keys = keys
        val asked = mutableListOf<List<String>>()
        var reads = 0
        override fun observe(): Flow<Result<ToshiakiExternalWatcherSnapshot>> = flow {
            reads++
            emit(Result.success(ToshiakiExternalWatcherSnapshot(true, true, entries = keys.take(100).map { key ->
                ToshiakiExternalWatcherEntry(key, true, key, 1, "https://may.2chan.net/b/res/1.htm",
                    shown = ShownPatrolResult.InNijilog(key))
            }, fromNijilog = true)))
        }
        override suspend fun delete(shown: ShownPatrolResult) = deleteShown(listOf(shown))
        override suspend fun deleteShown(shown: List<ShownPatrolResult>): Result<PatrolDeleteOutcome> {
            val named = shown.map { (it as ShownPatrolResult.InNijilog).providerKey }
            asked += named
            val removed = keys.count { it in named }
            keys = keys - named.toSet()
            return Result.success(if (removed > 0) PatrolDeleteOutcome.Deleted else PatrolDeleteOutcome.NothingDeleted)
        }
        override fun openManager() = Result.success(Unit)
    }

    @Test fun aRowIsDeletedFromTheSourceItWasShownFromAfterTheSettingChanged() = runTest {
        val now = System.currentTimeMillis()
        val repository = ClassicWatcherRepository(store)
        repository.recordAll(listOf(match(1, now)))
        val nijilog = Nijilog(listOf("n1"))
        val watcher = ToshiakiSelectableWatcher(store, nijilog)

        val inApp = watcher.observe().first().getOrThrow().entries.single().shown!!
        val outside = run {
            store.savePreference(CLASSIC_WATCH_EXTERNAL_KEY, "ON")
            watcher.observe().first().getOrThrow().entries.single().shown!!
        }
        // Shown from the app's own patrol, deleted while にじろぐ is chosen: the app's result goes, にじろぐ is not asked.
        assertEquals(PatrolDeleteOutcome.Deleted, watcher.delete(inApp).getOrThrow())
        assertEquals(emptyList(), nijilog.asked)
        assertEquals(emptyList(), repository.load(now))
        // Shown from にじろぐ, deleted after the app's own is chosen again: にじろぐ is asked for that row.
        store.savePreference(CLASSIC_WATCH_EXTERNAL_KEY, "OFF")
        assertEquals(PatrolDeleteOutcome.Deleted, watcher.delete(outside).getOrThrow())
        assertEquals(listOf(listOf("n1")), nijilog.asked)
    }

    @Test fun deleteAllNamesTheRowsShownAndNoMore() = runTest {
        val nijilog = Nijilog((1..150).map { "k$it" })
        val results = PatrolResults(nijilog, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        backgroundScope.launch { results.show() }
        runCurrent()
        val shown = results.deletable
        assertEquals(100, shown.size)
        nijilog.keys = nijilog.keys + "found-after"
        results.deleteShown(shown)
        runCurrent()
        assertEquals(listOf((1..100).map { "k$it" }), nijilog.asked)
        assertEquals((101..150).map { "k$it" } + "found-after", nijilog.keys)
        assertNull(results.notice)
        // The selection にじろぐ gets names each row: equality only, never "every row with a key".
        assertEquals("strKey IN (?,?)", nijilogKeySelection(2))
        assertFailsWith<IllegalArgumentException> { nijilogKeySelection(0) }
        assertFailsWith<IllegalArgumentException> { nijilogKeySelection(101) }
    }

    @Test fun aListLeftOpenDoesNotDeleteTheSameThreadFoundAgain() = runTest {
        val now = System.currentTimeMillis()
        val repository = ClassicWatcherRepository(store)
        repository.recordAll(listOf(match(1, now - 1_000)))
        val watcher = ToshiakiInternalWatcher(store)
        val oldList = watcher.observe().first().getOrThrow().entries
        // Deleted elsewhere (the watch, another mode), then found again by a word it was not deleted with.
        repository.deleteEachFound(repository.load(now).map { it.found }, now)
        repository.recordAll(listOf(match(1, now, "犬")))

        assertEquals(PatrolDeleteOutcome.Deleted, watcher.deleteShown(oldList.mapNotNull { it.shown }).getOrThrow())
        assertEquals(listOf("犬"), repository.load(now).map { it.keyword })
    }

    @Test fun anOlderReadNeverReplacesANewerOne() = runTest {
        var reads = 0
        val watcher = object : ToshiakiExternalWatcher {
            override fun observe() = flow {
                val read = ++reads
                // The first read is slow and ends after the second.
                if (read == 1) delay(1_000)
                emit(Result.success(ToshiakiExternalWatcherSnapshot(true, true, message = "read $read", fromNijilog = true)))
            }
            override suspend fun delete(shown: ShownPatrolResult) = Result.success(PatrolDeleteOutcome.Deleted)
            override suspend fun deleteShown(shown: List<ShownPatrolResult>) = Result.success(PatrolDeleteOutcome.Deleted)
            override fun openManager() = Result.success(Unit)
        }
        val results = PatrolResults(watcher, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        backgroundScope.launch { results.show() }
        runCurrent()
        results.reload()
        settle()
        assertEquals("read 2", results.snapshot?.message)
    }

    @Test fun aFailedDeleteIsStillToldAfterTheReadThatFollowsIt() = runTest {
        val watcher = object : ToshiakiExternalWatcher {
            override fun observe() = flow {
                delay(10)
                emit(Result.success(ToshiakiExternalWatcherSnapshot(true, true, message = "外部にじろぐの結果", fromNijilog = true)))
            }
            override suspend fun delete(shown: ShownPatrolResult) = Result.failure<PatrolDeleteOutcome>(IllegalStateException("削除失敗"))
            override suspend fun deleteShown(shown: List<ShownPatrolResult>) = delete(shown.first())
            override fun openManager() = Result.success(Unit)
        }
        val results = PatrolResults(watcher, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        backgroundScope.launch { results.show() }
        settle()
        // The answer says the row was not deleted: a row swiped away is put back.
        assertEquals(false, results.delete(ShownPatrolResult.InNijilog("k")))
        settle()
        assertEquals("外部にじろぐの結果", results.snapshot?.message)
        assertEquals("削除失敗", results.notice)
        // A delete that found nothing to remove says so too.
        val nijilog = Nijilog(listOf("a"))
        val other = PatrolResults(nijilog, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        assertEquals(false, other.delete(ShownPatrolResult.InNijilog("gone")))
        assertTrue(other.notice!!.startsWith("削除する結果が見つかりませんでした"))
        assertEquals(true, other.delete(ShownPatrolResult.InNijilog("a")), "a row deleted says so")
    }

    /** A source whose deletes wait for [gate]; [asked] counts the deletes it received. */
    private class SlowDeletes : ToshiakiExternalWatcher {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        override fun observe() = flow { emit(Result.success(ToshiakiExternalWatcherSnapshot(true, true, fromNijilog = true))) }
        override suspend fun delete(shown: ShownPatrolResult): Result<PatrolDeleteOutcome> {
            asked.incrementAndGet()
            gate.await()
            return Result.success(PatrolDeleteOutcome.NothingDeleted)
        }
        override suspend fun deleteShown(shown: List<ShownPatrolResult>) = delete(shown.first())
        override fun openManager() = Result.success(Unit)
    }

    @Test fun aDeleteSentIsToldWhenTheScreenThatAskedGoesAway() = runTest {
        val source = SlowDeletes()
        val results = PatrolResults(source, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val screen = launch { results.delete(ShownPatrolResult.InNijilog("k")) }
        runCurrent()
        assertEquals(1, source.asked.get())
        screen.cancel()
        runCurrent()
        source.gate.complete(Unit)
        runCurrent()
        assertTrue(results.notice!!.startsWith("削除する結果が見つかりませんでした"))
    }

    @Test fun deletesPastTheCapAreRefusedAtOnceAndSaidSo() = runTest {
        val source = SlowDeletes()
        val results = PatrolResults(source, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        // One running and fifteen waiting fill the sixteen places.
        val asked = List(16) { launch { results.delete(ShownPatrolResult.InNijilog("k$it")) } }
        runCurrent()
        assertEquals(1, source.asked.get())
        results.delete(ShownPatrolResult.InNijilog("one more"))
        assertEquals(PATROL_DELETES_BUSY, results.notice)
        source.gate.complete(Unit)
        asked.forEach { it.join() }
        assertEquals(16, source.asked.get())
    }
}

/** Runs what is due within five seconds of test time, the background holder's reads included (advanceUntilIdle does not
 * wait for background work, so it returned before the list was read). */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private fun TestScope.settle() {
    advanceTimeBy(5_000)
    runCurrent()
}
