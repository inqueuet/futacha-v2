@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE", "DEPRECATION")

package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import coil3.ImageLoader
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.state.AppStateSeedDefaults
import com.valoser.futacha.shared.ui.FutachaApp
import com.valoser.futacha.shared.ui.board.boards.mockBoardSummaries
import com.valoser.futacha.shared.ui.board.boards.mockThreadHistory
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * 11-5: in the futacha mode the catalog keeps its back stack entry while a thread is open above it, so going back
 * shows the catalog as it was without loading it again. Pull-to-refresh still loads.
 */
class FutachaCatalogReturnInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var loader: ImageLoader
    private val catalogLoads = AtomicInteger()
    private val board = BoardSummary("return-check", "戻り確認板", "test", "https://may.2chan.net/b/futaba.php", "")
    private val item = CatalogItem("2001", "https://may.2chan.net/b/res/2001.htm", "戻り確認スレ", null, null, replyCount = 2)
    private val page = ThreadPage("2001", "戻り確認スレ", null, null, (1..2).map { index ->
        Post(id = "${2000 + index}", author = null, subject = null, timestamp = "26/12/02(水)12:00:00",
            messageHtml = "RETURN-POST-$index", imageUrl = null, thumbnailUrl = null)
    })

    private val repository = object : BoardRepository by FakeBoardRepository() {
        private fun counted(): List<CatalogItem> { catalogLoads.incrementAndGet(); return listOf(item) }
        override suspend fun getCatalog(board: String, mode: CatalogMode) = counted()
        override suspend fun getCatalogWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) = counted()
        override suspend fun getCatalogPage(board: String, mode: CatalogMode) = CatalogPageContent(counted())
        override suspend fun getCatalogPageWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) =
            CatalogPageContent(counted())
        override suspend fun getThread(board: String, threadId: String) = page
        override suspend fun getThreadByUrl(threadUrl: String) = page
        override suspend fun getThreadContent(board: String, threadId: String) = ThreadPageContent(page)
        override suspend fun getThreadContentByUrl(threadUrl: String) = ThreadPageContent(page)
    }

    @Before fun prepare() {
        loader = ImageLoader(rule.activity)
    }

    @After fun cleanup() {
        rule.runOnUiThread { rule.activity.setContent {} }
        loader.shutdown()
    }

    private fun waitForText(text: String, timeoutMs: Long = 15_000) {
        rule.waitUntil(timeoutMs) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun backFromAThreadShowsTheCatalogWithoutLoadingItAgain() {
        // 12-S6 (S6R-M5): the app's own store, whose boards may be on the table once imported.
        val appStore = (rule.activity.application as FutachaApplication).appStateStore
        runBlocking { appStore.seedIfEmpty(AppStateSeedDefaults(boards = mockBoardSummaries, history = mockThreadHistory)) }
        val previousBoards = runBlocking { appStore.boards.first() }
        val previousHistory = runBlocking { appStore.history.first() }
        try {
            runBlocking {
                appStore.setBoards(listOf(board))
                appStore.setHistory(emptyList())
            }
            rule.setContent {
                CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
                    FutachaApp(stateStore = appStore, sharedRepository = repository)
                }
            }
            waitForText("戻り確認板")
            rule.onAllNodesWithText("戻り確認板").onFirst().performClick()
            waitForText("戻り確認スレ")
            rule.waitForIdle()
            assertEquals(1, catalogLoads.get())

            rule.onAllNodesWithText("戻り確認スレ").onFirst().performClick()
            waitForText("RETURN-POST-2")

            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            // The thread's title also says 戻り確認スレ, and the history drawer shows the first post, so wait for the second post to go.
            val left = runCatching {
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithText("RETURN-POST-2", substring = true).fetchSemanticsNodes().isEmpty()
                }
            }
            if (left.isFailure) {
                val shown = rule.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                    .mapNotNull { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString() }
                throw AssertionError("still on the thread after Back: $shown", left.exceptionOrNull())
            }
            waitForText("戻り確認スレ")
            rule.waitForIdle()
            assertEquals("back from the thread must not load the catalog again", 1, catalogLoads.get())
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            runBlocking {
                appStore.setBoards(previousBoards)
                appStore.setHistory(previousHistory)
            }
        }
    }

    /** Seeds the one board, shows the app (inside `if (shown)`), and restores the store afterwards. */
    private fun withApp(shown: androidx.compose.runtime.MutableState<Boolean>, body: () -> Unit) {
        // 12-S6 (S6R-M5): the app's own store, whose boards may be on the table once imported.
        val appStore = (rule.activity.application as FutachaApplication).appStateStore
        runBlocking { appStore.seedIfEmpty(AppStateSeedDefaults(boards = mockBoardSummaries, history = mockThreadHistory)) }
        val previousBoards = runBlocking { appStore.boards.first() }
        val previousHistory = runBlocking { appStore.history.first() }
        try {
            runBlocking {
                appStore.setBoards(listOf(board))
                appStore.setHistory(emptyList())
            }
            rule.setContent {
                CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
                    if (shown.value) FutachaApp(stateStore = appStore, sharedRepository = repository)
                }
            }
            body()
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            runBlocking {
                appStore.setBoards(previousBoards)
                appStore.setHistory(previousHistory)
            }
        }
    }

    // 11-5 kept the catalog only while a thread is above it. Leaving it for the board list pops its entry and clears
    // its ViewModel, so the next visit loads (the design's pinning test that was not written; Phase 11 audit).
    @Test fun leavingTheCatalogForTheBoardListAndComingBackLoadsItAgain() = withApp(androidx.compose.runtime.mutableStateOf(true)) {
        waitForText("戻り確認板")
        rule.onAllNodesWithText("戻り確認板").onFirst().performClick()
        waitForText("戻り確認スレ")
        rule.waitForIdle()
        assertEquals(1, catalogLoads.get())

        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitUntil(15_000) { rule.onAllNodesWithText("戻り確認スレ", substring = true).fetchSemanticsNodes().isEmpty() }
        waitForText("戻り確認板")
        rule.onAllNodesWithText("戻り確認板").onFirst().performClick()
        waitForText("戻り確認スレ")
        rule.waitForIdle()
        assertEquals("a catalog opened again from the board list must load", 2, catalogLoads.get())
    }

    // Phase 11 audit: when the whole app content leaves composition and comes back in the same Activity (a failed mode
    // switch, the network error screen and its retry), the catalog entry's ViewModel was still in the Activity's store
    // and the board opened again showed the old catalog without loading.
    @Test fun afterTheAppContentCameBackABoardOpenedAgainLoadsItsCatalog() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        withApp(shown) {
            waitForText("戻り確認板")
            rule.onAllNodesWithText("戻り確認板").onFirst().performClick()
            waitForText("戻り確認スレ")
            rule.waitForIdle()
            assertEquals(1, catalogLoads.get())

            rule.runOnUiThread { shown.value = false }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("戻り確認スレ", substring = true).fetchSemanticsNodes().isEmpty() }
            rule.runOnUiThread { shown.value = true }
            waitForText("戻り確認板")
            // The app comes back at the board list, or at the catalog it was on; either way that board's catalog loads.
            if (rule.onAllNodesWithText("戻り確認スレ", substring = true).fetchSemanticsNodes().isEmpty()) {
                rule.onAllNodesWithText("戻り確認板").onFirst().performClick()
            }
            waitForText("戻り確認スレ")
            rule.waitForIdle()
            assertEquals("the catalog from before the app content left was shown without loading", 2, catalogLoads.get())
        }
    }

    /**
     * 11-6: a thread link from outside (browser, notification, watch) opens the thread with its board's catalog under
     * it in the back stack, so Back goes to that catalog, then to the board list, as a thread opened by hand.
     */
    @Test fun aThreadLinkOpensTheThreadAndBackGoesToItsCatalogThenTheBoardList() {
        // 12-S6 (S6R-M5): the app's own store, whose boards may be on the table once imported.
        val appStore = (rule.activity.application as FutachaApplication).appStateStore
        runBlocking { appStore.seedIfEmpty(AppStateSeedDefaults(boards = mockBoardSummaries, history = mockThreadHistory)) }
        val previousBoards = runBlocking { appStore.boards.first() }
        val previousHistory = runBlocking { appStore.history.first() }
        val consumed = mutableListOf<String>()
        try {
            runBlocking {
                appStore.setBoards(listOf(board))
                appStore.setHistory(emptyList())
            }
            rule.setContent {
                CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
                    var link by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(item.threadUrl) }
                    FutachaApp(
                        stateStore = appStore,
                        sharedRepository = repository,
                        platformThreadDeepLink = link,
                        onPlatformThreadDeepLinkConsumed = { consumed += it; link = null }
                    )
                }
            }
            waitForText("RETURN-POST-2")
            rule.runOnIdle { assertEquals(listOf(item.threadUrl), consumed) }

            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("RETURN-POST-2", substring = true).fetchSemanticsNodes().isEmpty() }
            // The board's catalog: its refresh action and the thread in the grid.
            rule.waitUntil(15_000) { rule.onAllNodesWithText("カタログ更新").fetchSemanticsNodes().isNotEmpty() }
            waitForText("戻り確認スレ")

            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("カタログ更新").fetchSemanticsNodes().isEmpty() }
            waitForText("戻り確認板")
            rule.onAllNodesWithContentDescription("メニュー").onFirst().assertExists()
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            runBlocking {
                appStore.setBoards(previousBoards)
                appStore.setHistory(previousHistory)
            }
        }
    }
}
