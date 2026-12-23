package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.classic.CLASSIC_BACKGROUND_WATCH_TIME_PREFERENCE
import com.valoser.futacha.shared.classic.CLASSIC_WATCH_RULES_KEY
import com.valoser.futacha.shared.classic.CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE
import com.valoser.futacha.shared.classic.PATROL_RETRY_MILLIS
import com.valoser.futacha.shared.classic.PatrolCheck
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicWatchRule
import com.valoser.futacha.shared.classic.encodeValidCompatWatchRules
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The foreground watch is done only when every watched board was read with the words of now and what it found was
 * saved: a pass resumed after the words changed watches again the boards done with the earlier words, and a try that
 * missed a board (not read, or its matches not saved) writes no watch time, so the background work still sees it due.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatForegroundWatchDoneTest {
    private val boards = (1..3).map { ClassicBoard("b$it", "板$it", "https://may.2chan.net/$it/", "https://may.2chan.net/$it/futaba.php", it) }
    private fun rules(vararg words: String) = mapOf(CLASSIC_WATCH_RULES_KEY to encodeValidCompatWatchRules(words.map { ClassicWatchRule(it) }))
    private fun item(board: ClassicBoard) = CatalogItem("1", "${board.canonicalUrl}res/1.htm", "猫 犬 のスレ", null, null, replyCount = 1)

    private fun withStore(block: suspend kotlinx.coroutines.CoroutineScope.(com.valoser.futacha.shared.classic.ClassicStore) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("futacha-foreground-watch").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try { store.initialize(); boards.forEach { store.upsertBoard(it) }; block(store) } finally { store.close(); directory.deleteRecursively() }
    }

    /** A done → B cut off → the words change → resumed: A is watched again with the new words. */
    @Test fun aResumedPassWatchesAgainTheBoardsDoneWithEarlierWords() = withStore { store ->
        val fetched = Collections.synchronizedList(mutableListOf<String>())
        var hold: CompletableDeferred<Unit>? = CompletableDeferred()
        val secondStarted = CompletableDeferred<Unit>()
        val repository = object : BoardRepository by FakeBoardRepository() {
            override suspend fun getCatalogWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings): List<CatalogItem> {
                fetched += board
                if (board == boards[1].originalUrl) { secondStarted.complete(Unit); hold?.await() }
                return emptyList()
            }
        }
        var words = rules("猫")
        val progress = ToshiakiForegroundPassProgress()
        fun loop() = launch {
            runCompatForegroundRefreshLoop(store, repository, null, preferences = { words }, tabs = { emptyList() }, boards = { boards },
                histories = { emptyList() }, persist = { _, _ -> }, progress = progress)
        }
        val first = loop()
        withTimeout(10_000) { secondStarted.await() }
        first.cancelAndJoin()
        hold = null
        words = rules("犬")
        val second = loop()
        withTimeout(10_000) { while (fetched.size < 5) yield() }
        second.cancelAndJoin()
        assertEquals(listOf(0, 1, 0, 1, 2).map { boards[it].originalUrl }, fetched.toList())
    }

    private enum class Miss { NONE, ONE_BOARD_NOT_READ, EVERY_BOARD_NOT_READ, ONE_SAVE_FAILED }

    private fun tab(board: ClassicBoard) = com.valoser.futacha.shared.classic.ClassicTab(
        key = "t-${board.key}", canonicalUrl = "${board.canonicalUrl}res/9.htm", originalUrl = "${board.canonicalUrl}res/9.htm",
        boardKey = board.key, boardName = board.name, threadNo = "9", title = "開いているスレ",
        insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = Long.MAX_VALUE / 2
    )

    /**
     * Every board read and saved: the watch time is written. Any board missed: it is not, and no new try comes at once.
     * With tabs open on every board the catalogs are first read for the reply counts (and the words checked there); a board
     * that loop could not finish is tried again by the watch loop in the same tick, which decides.
     */
    @Test fun theWatchTimeIsWrittenOnlyWhenEveryBoardWasWatchedAndSaved() {
        for (withTabs in listOf(false, true)) for (miss in Miss.entries) withStore { store ->
            val case = "$miss, tabs=$withTabs"
            val fetched = Collections.synchronizedList(mutableListOf<String>())
            val repository = object : BoardRepository by FakeBoardRepository() {
                override suspend fun getCatalogWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings): List<CatalogItem> {
                    fetched += board
                    val failing = when (miss) {
                        Miss.ONE_BOARD_NOT_READ -> board == boards[1].originalUrl
                        Miss.EVERY_BOARD_NOT_READ -> true
                        else -> false
                    }
                    if (failing) throw java.io.IOException("no network")
                    return listOf(item(boards.single { it.originalUrl == board }))
                }
            }
            val tickEnded = CompletableDeferred<Unit>()
            var saves = 0
            val progress = ToshiakiForegroundPassProgress()
            val loop = launch {
                runCompatForegroundRefreshLoop(store, repository, null,
                    preferences = { rules("猫") + ("compat.background.backgroundThreadUpdateCheck" to "usually") },
                    tabs = { if (withTabs) boards.map(::tab) else emptyList() },
                    boards = { boards }, histories = { emptyList() },
                    persist = { operation, block ->
                        // From the second save of matches on, every save fails (so a retry in the same tick fails too).
                        val failSave = miss == Miss.ONE_SAVE_FAILED && operation == "foreground watch history refresh" && saves++ >= 1
                        if (!failSave) runCatching { block() }
                        if (operation == "foreground watch timestamp") tickEnded.complete(Unit)
                    }, progress = progress)
            }
            // A tick whose every check missed stores no time: its end is the retry it noted.
            withTimeout(10_000) { while (!tickEnded.isCompleted && progress.retries.mayTry(PatrolCheck.WATCH, kotlin.time.Clock.System.now().toEpochMilliseconds())) yield() }
            val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
            if (withTabs) withTimeout(10_000) {
                while (store.loadPreference(CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE) == null && progress.retries.mayTry(PatrolCheck.UPDATE, now)) yield()
            }
            loop.cancelAndJoin()
            // The reply counts: their time only when every board's catalog was read (a save of matches is not theirs).
            val countsMissed = withTabs && miss in setOf(Miss.ONE_BOARD_NOT_READ, Miss.EVERY_BOARD_NOT_READ)
            if (withTabs) assertEquals(countsMissed, store.loadPreference(CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE) == null, "$case: counts")
            val written = store.preferences.first()[CLASSIC_BACKGROUND_WATCH_TIME_PREFERENCE]
            if (miss == Miss.NONE) assertTrue(written != null, case) else assertNull(written, case)
            // Without tabs each board is read once; with tabs a board the tab loop could not finish is read once more.
            val again = when (miss) { Miss.NONE -> 0; Miss.ONE_BOARD_NOT_READ -> 1; Miss.EVERY_BOARD_NOT_READ -> 3; Miss.ONE_SAVE_FAILED -> 2 }
            assertEquals(3 + if (withTabs) again else 0, fetched.size, case)
            // A missed try is tried again a little later, not at the next tick.
            assertEquals(miss == Miss.NONE, progress.retries.mayTry(PatrolCheck.WATCH, now + 60_000), case)
            assertTrue(progress.retries.mayTry(PatrolCheck.WATCH, now + PATROL_RETRY_MILLIS + 1_000), case)
        }
    }
}
