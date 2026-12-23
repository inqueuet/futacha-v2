package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicWatchMatch
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.classic.FoundPatrolResult
import com.valoser.futacha.shared.classic.found
import com.valoser.futacha.shared.classic.deleteShown
import com.valoser.futacha.shared.classic.ClassicSettingsBackup
import com.valoser.futacha.shared.classic.CLASSIC_WATCH_KEYWORD_SEPARATOR
import com.valoser.futacha.shared.classic.WATCH_WORD_MATCH_RESULT_PREFIX
import com.valoser.futacha.shared.classic.requireValidCompatPreference
import com.valoser.futacha.shared.classic.settingsOnly
import com.valoser.futacha.shared.classic.watchWordMatches
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Rule

/**
 * The watch's list as the phone makes it: which board an item opens on, nothing but counts under the app lock, no address
 * cut, the size kept whatever the texts, and the deletes answered once with what happened to the stored item.
 */
class WatchListBuilderTest {
    @get:Rule val never = NeverCalled()

    private val json = Json { ignoreUnknownKeys = true }
    private val encode: (WatchList) -> String = { json.encodeToString(WatchList.serializer(), it) }
    private val may = BoardSummary(id = "may-b", name = "虹裏", category = "", url = "https://may.2chan.net/b/futaba.php", description = "")

    private fun result(id: Int, boardKey: String, title: String = "猫 $id", keyword: String = "猫", url: String = "https://may.2chan.net/b/res/$id.htm") =
        ClassicWatchResult(
            ClassicHistoryEntry(url, url, boardKey, "板$boardKey", "$id", title, contentUpdatedAtEpochMillis = 1_000L + id),
            keyword = keyword, insertedAtEpochMillis = 500L + id,
        )

    private fun build(
        words: List<ClassicWatchResult> = emptyList(),
        patrol: List<ClassicWatchResult> = emptyList(),
        hidden: Boolean = false,
        answers: List<WatchListRemoveAnswer> = emptyList(),
    ) = buildWatchList(words, patrol, listOf(may), hidden, answers, encode)

    @Test fun anItemOpensOnItsRegisteredBoardOrByTheBoardsAddress() {
        val list = build(
            words = listOf(result(1, boardKey = "may-b"), result(2, boardKey = "img-b", url = "https://img.2chan.net/b/res/2.htm")),
            patrol = listOf(result(3, boardKey = com.valoser.futacha.shared.classic.shared.SharedKeys.board(may).compatBoardKey!!)),
        )
        assertEquals(listOf("may-b", "https://may.2chan.net/b/futaba.php", "虹裏"), list.watchWordMatches[0].let { listOf(it.boardId, it.boardUrl, it.boardName) })
        assertEquals(listOf("https://img.2chan.net/b/", "https://img.2chan.net/b/", "板img-b"), list.watchWordMatches[1].let { listOf(it.boardId, it.boardUrl, it.boardName) })
        assertEquals(listOf("may-b", "3", "https://may.2chan.net/b/res/3.htm"), list.patrol[0].let { listOf(it.boardId, it.threadId, it.key) })
    }

    @Test fun underTheAppLockOnlyTheCountsLeaveThePhone() {
        val list = build(words = listOf(result(1, "may-b")), patrol = listOf(result(2, "x"), result(3, "x")), hidden = true)
        assertEquals(WatchList(emptyList(), emptyList(), 1, 2, titlesHidden = true), list)
        assertTrue("猫" !in encode(list))
    }

    /** The check of the watched threads asks those the watch shows first: it knows how many that is. */
    @Test fun theLivenessCheckKnowsHowManyTheWatchShows() =
        assertEquals(WATCH_LIST_MAX_ITEMS, com.valoser.futacha.shared.classic.WATCHED_THREADS_SHOWN)

    /** Asked for by the people using it: a fallen thread is neither listed nor counted, and takes no live one's place. */
    @Test fun onlyTheThreadsStillThereAreListedAndCounted() {
        val results = (1..WATCH_LIST_MAX_ITEMS * 2).map { result(it, "x").copy(active = it % 2 == 0) }
        val even = results.filter { it.active }.map { it.history.threadNo }
        val list = build(words = results, patrol = results.take(3))
        assertEquals(even, list.watchWordMatches.map { it.threadId })
        assertEquals(WATCH_LIST_MAX_ITEMS, list.watchWordMatchTotal)
        assertEquals(listOf("2") to 1, list.patrol.map { it.threadId } to list.patrolTotal)
        assertTrue((list.watchWordMatches + list.patrol).all { it.alive })
        // Under the lock the counts are of the live ones too.
        assertEquals(WATCH_LIST_MAX_ITEMS to 1, build(results, results.take(3), hidden = true).let { it.watchWordMatchTotal to it.patrolTotal })
    }

    @Test fun anAddressIsNeverCutItsItemIsLeftOutAndCounted() {
        val long = "https://may.2chan.net/" + "b".repeat(WATCH_LIST_ADDRESS_MAX_CHARS) + "/res/9.htm"
        val list = build(patrol = listOf(result(9, "x", url = long), result(8, "x")))
        assertEquals(listOf("8"), list.patrol.map { it.threadId })
        assertEquals(2, list.patrolTotal)
        // The texts shown are cut (the phone keeps them whole).
        val title = "長".repeat(WATCH_LIST_TEXT_MAX_CHARS + 5)
        assertEquals(WATCH_LIST_TEXT_MAX_CHARS, build(patrol = listOf(result(1, "x", title = title))).patrol.single().title.length)
    }

    /** Below, at and over each count, and texts made as large as they get: the list stays within its bytes, newest kept. */
    @Test fun theListStaysWithinItsSizeWhateverItHolds() {
        val worst = "\u0001\"\\𠮷".repeat(WATCH_LIST_TEXT_MAX_CHARS) // escapes and 4-byte characters
        val address = "https://may.2chan.net/" + "\u0001".repeat(WATCH_LIST_ADDRESS_MAX_CHARS - 40) + "/res/"
        for (count in listOf(0, 1, WATCH_LIST_MAX_ITEMS - 1, WATCH_LIST_MAX_ITEMS, WATCH_LIST_MAX_ITEMS + 1, 100)) {
            for (texts in listOf("猫", worst)) for (base in listOf("https://may.2chan.net/b/res/", address)) {
                val results = (1..count).map { result(it, "x", title = texts, keyword = texts, url = "$base$it.htm") }
                val answers = (1..40).map { WatchListRemoveAnswer("c".repeat(WATCH_LIST_COMMAND_ID_MAX_CHARS) + it, it % 2 == 0) }
                val list = build(results, results, answers = answers)
                assertTrue(encode(list).encodeToByteArray().size <= WATCH_LIST_MAX_BYTES, "count $count")
                assertEquals(count, list.patrolTotal)
                assertTrue(list.patrol.size <= minOf(count, WATCH_LIST_MAX_ITEMS))
                assertEquals(results.take(list.patrol.size).map { it.history.threadNo }, list.patrol.map { it.threadId })
                assertEquals(answers.takeLast(WATCH_LIST_MAX_ANSWERS), list.removeAnswers)
                // Ordinary texts and addresses: every item up to the count is sent.
                if (texts == "猫" && base != address) assertEquals(minOf(count, WATCH_LIST_MAX_ITEMS), list.patrol.size)
            }
        }
    }

    /** The snapshot's own trimming never has to touch the list: the largest list fits beside the largest rest. */
    @Test fun theSnapshotKeepsTheWholeListWhenItTrimsTheRest() {
        val worst = "\u0001\"\\𠮷".repeat(WATCH_LIST_TEXT_MAX_CHARS)
        val results = (1..100).map { result(it, "x", title = worst, keyword = worst) }
        val list = build(results, results)
        val threads = (1..20).map { id ->
            WatchThreadSummary("$id", "b", worst, "https://may.2chan.net/b/", worst, null, 1, null, 0, 0L, false,
                (1..20).map { WatchPostPreview("$it", worst.repeat(5), null) })
        }
        val boards = (1..80).map { WatchBoard("$it", worst, worst, "https://may.2chan.net/$it/", false) }
        val snapshot = WatchSnapshot(1L, boards, threads, emptyList(), 0, 0, watchList = list)
        val fitted = fitWatchSnapshotWithinPayload(snapshot, 96 * 1024 - 1_024) { json.encodeToString(WatchSnapshot.serializer(), it) }!!
        assertEquals(list, fitted.snapshot.watchList)
    }

    @Test fun aWatchWordMatchIsKeptUnderTheSameAddressThePatrolKeeps() {
        val match = CatalogWatchAlertMatch("123", "may-b", "虹裏", "https://may.2chan.net/b/futaba.php", "猫", "", 4, 99L)
        val kept = watchWordMatchOf(match)!!
        assertEquals("https://may.2chan.net/b/res/123.htm", kept.history.canonicalUrl)
        assertEquals(listOf("may-b", "123", "猫"), listOf(kept.history.boardKey, kept.history.threadNo, kept.history.title))
        assertEquals(null, watchWordMatchOf(match.copy(threadId = "../1")))
    }

    // ---- The deletes ----

    private class Store {
        val preferences = MutableStateFlow<Map<String, String>>(emptyMap())
        var failWrites = false
        val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, args ->
            when (method.name) {
                "getPreferences" -> preferences
                "getBoards" -> MutableStateFlow(emptyList<ClassicBoard>())
                "getTabs" -> MutableStateFlow(emptyList<ClassicTab>())
                "savePreferences" -> {
                    if (failWrites) throw java.io.IOException("disk full")
                    @Suppress("UNCHECKED_CAST")
                    val values = args[0] as Map<String, String?>
                    values.forEach { (key, value) -> if (value != null) requireValidCompatPreference(key, value) }
                    preferences.value = preferences.value.toMutableMap().apply {
                        values.forEach { (key, value) -> if (value == null) remove(key) else put(key, value) }
                    }
                    Unit
                }
                else -> error("Unexpected store call: ${method.name}")
            }
        } as ClassicStore
    }

    private fun match(id: Int) = ClassicWatchMatch(result(id, "may-b").history.copy(contentUpdatedAtEpochMillis = 900L + id), isNew = true, words = listOf("猫"))

    /** The two lists share a store and never see or delete each other's items; the settings backup carries neither. */
    @Test fun theWatchWordListIsKeptApartFromThePatrolsAndOutOfTheBackup() = runBlocking {
        val f = Store()
        val words = watchWordMatches(f.store)
        val patrol = ClassicWatcherRepository(f.store)
        words.recordAll(listOf(match(1), match(2)))
        patrol.recordAll(listOf(match(1)))
        assertEquals(listOf("2", "1"), words.observeShown { 1_000L }.first().map { it.history.threadNo })
        words.deleteShown("https://may.2chan.net/b/res/1.htm", shownAt = 1_000L)
        assertEquals(listOf("2"), words.observeShown { 1_000L }.first().map { it.history.threadNo })
        assertEquals(listOf("1"), patrol.observeShown { 1_000L }.first().map { it.history.threadNo })
        // A deleted match found again stays out, as a deleted patrol result does.
        words.recordAll(listOf(match(1)))
        assertEquals(listOf("2"), words.load(1_000L).map { it.history.threadNo })
        assertTrue(f.preferences.value.keys.any { it.startsWith(WATCH_WORD_MATCH_RESULT_PREFIX) })
        val backup = ClassicSettingsBackup(exportedAtEpochMillis = 0L, preferences = f.preferences.value).settingsOnly()
        assertTrue(backup.preferences.keys.none { it.startsWith(WATCH_WORD_MATCH_RESULT_PREFIX) || it.startsWith("compat.watcher.result.") })
        // Past the retention, the list no longer shows them.
        assertEquals(emptyList(), words.observeShown { 1_000L + 8L * 24 * 60 * 60 * 1000 }.first())
    }

    /** Done, failed (the item stays), cancelled (no answer): each delete is answered at most once, the newest kept. */
    @Test fun aDeleteIsAnsweredWithWhatHappenedToTheStoredItem() = runBlocking {
        val f = Store()
        val patrol = ClassicWatcherRepository(f.store)
        patrol.recordAll(listOf(match(1), match(2)))
        val removals = WatchListRemovals(
            removeWatchWordMatch = { _, _ -> never("not this list") },
            removePatrolResult = { key, foundAt -> patrol.deleteFound(FoundPatrolResult(key, foundAt), 2_000L) },
        )
        fun delete(id: Int, commandId: String) =
            ReceivedWatchCommand.RemoveFromWatchList(WatchListKind.Patrol, "https://may.2chan.net/b/res/$id.htm", 900L + id, commandId)

        removals.remove(delete(1, "c-1"))
        assertEquals(WatchListRemoveAnswer("c-1", true), removals.answers.value.last())
        assertEquals(listOf("2"), patrol.load(2_000L).map { it.history.threadNo })

        f.failWrites = true
        removals.remove(delete(2, "c-2"))
        assertEquals(WatchListRemoveAnswer("c-2", false), removals.answers.value.last())
        f.failWrites = false
        assertEquals(listOf("2"), patrol.load(2_000L).map { it.history.threadNo })

        val cancelled = WatchListRemovals({ _, _ -> throw CancellationException("stopped") }, { _, _ -> throw CancellationException("stopped") })
        assertFailsWith<CancellationException> { cancelled.remove(delete(2, "c-3")) }
        assertEquals(emptyList(), cancelled.answers.value)

        assertEquals(listOf(WatchListRemoveAnswer("c-1", true), WatchListRemoveAnswer("c-2", false)), removals.answers.value)
        repeat(WATCH_LIST_MAX_ANSWERS + 3) { removals.remove(delete(9, "n-$it")) }
        assertEquals(WATCH_LIST_MAX_ANSWERS, removals.answers.value.size)
        assertEquals("n-${WATCH_LIST_MAX_ANSWERS + 2}", removals.answers.value.last().commandId)
    }

    /**
     * A delete from an older list names the result it showed: the same address found again since (deleted on the phone,
     * then found by another word) is a newer result, and stays. Before, the delete went by the address and removed it.
     */
    @Test fun aDeleteFromAnOlderListLeavesANewerResultOfTheSameAddress() = runBlocking {
        val f = Store()
        val patrol = ClassicWatcherRepository(f.store)
        val url = "https://may.2chan.net/b/res/1.htm"
        patrol.recordAll(listOf(match(1)))
        val shownOnTheWatch = patrol.load(1_000L).single().insertedAtEpochMillis
        patrol.deleteShown(url, shownAt = 1_000L)
        // Found again, by a word it was not deleted with: a newer result.
        patrol.recordAll(listOf(match(1).let { it.copy(history = it.history.copy(contentUpdatedAtEpochMillis = 1_500L), words = listOf("犬")) }))
        val newer = patrol.load(1_600L).single()
        assertTrue(newer.insertedAtEpochMillis != shownOnTheWatch)
        val removals = WatchListRemovals({ _, _ -> never("not this list") }, { key, at -> patrol.deleteFound(FoundPatrolResult(key, at), 2_000L) })
        removals.remove(ReceivedWatchCommand.RemoveFromWatchList(WatchListKind.Patrol, url, shownOnTheWatch, "old"))
        assertEquals(WatchListRemoveAnswer("old", false), removals.answers.value.last())
        assertEquals(listOf(newer), patrol.load(2_000L))
        // The newer one, named by its own time, goes.
        removals.remove(ReceivedWatchCommand.RemoveFromWatchList(WatchListKind.Patrol, url, newer.insertedAtEpochMillis, "new"))
        assertEquals(WatchListRemoveAnswer("new", true), removals.answers.value.last())
        assertEquals(emptyList(), patrol.load(2_000L))
        // Asked again (the item already deleted): nothing of it is shown, which is what was asked.
        removals.remove(ReceivedWatchCommand.RemoveFromWatchList(WatchListKind.Patrol, url, newer.insertedAtEpochMillis, "again"))
        assertEquals(WatchListRemoveAnswer("again", true), removals.answers.value.last())
    }

    /**
     * The list watched on (as the watch's snapshot does) leaves a result once its retention passes, with nothing written
     * and nothing else changed. Before, the retention was applied only when the rows changed, and the watch kept showing
     * a result past its 7 days.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aListWatchedOnLeavesAResultWhenItsRetentionPassesWithNothingWritten() = kotlinx.coroutines.test.runTest {
        val f = Store()
        // The test's own dispatcher for the decoding: the retention is waited for on the test's clock.
        val patrol = ClassicWatcherRepository(f.store, backgroundDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        patrol.recordAll(listOf(match(1), match(2))) // found at 901 and 902
        val before = f.preferences.value
        val seen = mutableListOf<List<String>>()
        backgroundScope.launch {
            patrol.observeShown { testScheduler.currentTime }.collect { shown -> seen += shown.map { it.history.threadNo } }
        }
        runCurrent()
        assertEquals(listOf("2", "1"), seen.last())
        val retention = com.valoser.futacha.shared.classic.CLASSIC_WATCH_RETENTION_MILLIS
        advanceTimeBy(901 + retention)
        runCurrent()
        assertEquals(listOf("2", "1"), seen.last(), "still within its 7 days at the last moment")
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("2"), seen.last())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(emptyList(), seen.last())
        assertEquals(listOf(listOf("2", "1"), listOf("2"), emptyList()), seen)
        assertEquals(before, f.preferences.value)
    }

    /**
     * Under the lock nothing of the history says what is read: every thread keeps its counts and address but not its
     * title, picture or preview, and the tile's title (the first thread's) is the lock's. Before, only the watch list was
     * hidden and the history's titles and previews stayed readable on the wrist.
     */
    @Test fun theHistoryLeavesThePhoneWithoutTitlesPicturesOrPreviewsUnderTheLock() {
        val thread = WatchThreadSummary(
            threadId = "1", boardId = "b", boardName = "虹裏", boardUrl = "https://may.2chan.net/b/", title = "ひみつのスレ",
            thumbnailUrl = "https://may.2chan.net/b/thumb/1s.jpg", replyCount = 10, previousReplyCount = 8, newReplyCount = 2,
            lastVisitedEpochMillis = 5L, isWatchWordMatch = false, previewPosts = listOf(WatchPostPreview("2", "本文", null))
        )
        val snapshot = WatchSnapshot(1L, emptyList(), listOf(thread), emptyList(), 2, 0)
        assertEquals(snapshot, snapshot.asAllowedNow(titlesHiddenNow = false))
        val locked = snapshot.asAllowedNow(titlesHiddenNow = true)
        val hidden = locked.threads.single()
        assertEquals(WATCH_LOCKED_THREAD_TITLE, hidden.title)
        assertEquals(null, hidden.thumbnailUrl)
        assertEquals(emptyList(), hidden.previewPosts)
        assertEquals(thread.copy(title = hidden.title, thumbnailUrl = null, previewPosts = emptyList()), hidden)
        assertEquals(locked, locked.asAllowedNow(titlesHiddenNow = true), "hiding twice changes nothing")
        assertTrue("ひみつ" !in kotlinx.serialization.json.Json.encodeToString(WatchSnapshot.serializer(), locked))
    }

    /**
     * The lock set after the list was built (while the previews were read) is applied as the snapshot leaves the phone:
     * the list keeps only its totals. Before, the list built with its titles was written after the lock.
     */
    @Test fun aListBuiltBeforeTheLockLeavesThePhoneWithoutItsItemsOnceTheLockIsSet() {
        val item = WatchListItem("https://may.2chan.net/b/res/1.htm", "may-b", "https://may.2chan.net/b/", "1", "猫", "虹裏", "猫", 1L, true)
        val list = WatchList(listOf(item), listOf(item), 3, 4, titlesHidden = false, removeAnswers = listOf(WatchListRemoveAnswer("c", true)))
        val snapshot = WatchSnapshot(1L, emptyList(), emptyList(), emptyList(), 0, 0, watchList = list)
        assertEquals(snapshot, snapshot.asAllowedNow(titlesHiddenNow = false))
        val locked = snapshot.asAllowedNow(titlesHiddenNow = true).watchList!!
        assertEquals(WatchList(emptyList(), emptyList(), 3, 4, titlesHidden = true, removeAnswers = list.removeAnswers), locked)
        // A list without one, or hidden already, is left as it is.
        val none = snapshot.copy(watchList = null)
        assertEquals(none, none.asAllowedNow(true))
        val hidden = snapshot.copy(watchList = locked)
        assertEquals(hidden, hidden.asAllowedNow(true))
        // The hidden list is not held back for the inputs to settle.
        assertEquals(0L, watchSnapshotSettleMillis(listHidden = true, settledMillis = 1_000L))
        assertEquals(1_000L, watchSnapshotSettleMillis(listHidden = false, settledMillis = 1_000L))
    }

    /**
     * A watch-word match knows no word, so a thread deleted from the watch-word list stays out for its deletion's 7 days
     * however often a catalog check finds it again, and comes back after them; the patrol's result comes back at once
     * for a word it was not deleted with. The difference is intended (the check keeps no word) and written at
     * [watchWordMatchOf].
     */
    @Test fun aDeletedWatchWordMatchStaysOutForItsSevenDaysWhicheverWordFindsItAgain() = runBlocking {
        val f = Store()
        val words = watchWordMatches(f.store)
        val day = 24L * 60 * 60 * 1000
        fun found(at: Long) = watchWordMatchOf(
            CatalogWatchAlertMatch("1", "may-b", "虹裏", "https://may.2chan.net/b/futaba.php", "猫", "", 3, at),
        )!!
        words.recordAll(listOf(found(1_000L)))
        val shown = words.load(1_000L).single()
        assertEquals("", shown.keyword)
        assertTrue(words.deleteFound(shown.found, now = 2_000L))
        words.recordAll(listOf(found(3_000L)))
        words.recordAll(listOf(found(2_000L + 6 * day)))
        assertEquals(emptyList(), words.load(2_000L + 6 * day))
        // After its record's 7 days, a new detection shows it again.
        words.recordAll(listOf(found(2_001L + 7 * day + 1)))
        assertEquals(listOf("1"), words.load(2_001L + 7 * day + 1).map { it.history.threadNo })

        // The patrol's deleted result comes back for a word it was not deleted with.
        val patrol = ClassicWatcherRepository(f.store)
        patrol.recordAll(listOf(match(5)))
        val patrolShown = patrol.load(1_000L).single()
        patrol.deleteFound(patrolShown.found, now = 1_000L)
        patrol.recordAll(listOf(match(5).copy(words = listOf("猫", "犬"), history = match(5).history.copy(contentUpdatedAtEpochMillis = 1_001L))))
        assertEquals(listOf("5"), patrol.load(1_001L).map { it.history.threadNo })
    }
}
