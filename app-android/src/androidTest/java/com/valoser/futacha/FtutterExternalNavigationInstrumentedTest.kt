package com.valoser.futacha

import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
import com.valoser.futacha.shared.testing.letTimePass
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.espresso.Espresso
import coil3.ImageLoader
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.ui.ftutter.*
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.parseFtutterTabs

/** Calls the real mode entry API used by browser, single watch-alert and watch-to-phone routing. No network. */
class FtutterExternalNavigationInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val a = BoardSummary("m62-a", "外部A", "test", "https://may.2chan.net/b/", "")
    private val b = a.copy(id = "m62-b", name = "外部B", url = "https://img.2chan.net/b/")
    private val existingUrl = "${a.url}res/99.htm"
    private val stateStore = AppStateStore(BaseInMemoryPlatformStateStorage())
    private var boards by mutableStateOf(listOf(a, b))
    /** The store the viewed thread is noted in; none in the tests of the navigation alone. */
    private var noteStore: com.valoser.futacha.shared.classic.ClassicStore? = null
    private val noted = CopyOnWriteArrayList<Int>()
    private var threadLink by mutableStateOf<String?>(null)
    private var boardLink by mutableStateOf<String?>(null)
    private var preferences by mutableStateOf(mapOf(FtutterKeys.DELETE_KEY to "auditm62", FtutterKeys.TABS to encodeFtutterList(listOf(existingUrl))))
    private val consumedThreads = CopyOnWriteArrayList<String>()
    private val consumedBoards = CopyOnWriteArrayList<String>()
    private val calls = CopyOnWriteArrayList<Pair<String, String>>()
    private lateinit var loader: ImageLoader
    private val repository = object : BoardRepository by FakeBoardRepository() {
        override suspend fun getThreadContent(board: String, threadId: String): ThreadPageContent {
            calls += board to threadId
            return ThreadPageContent(ThreadPage(threadId, null, null, null, listOf(Post(threadId,
                author = null, subject = null, timestamp = "", messageHtml = "m62-body-$threadId", imageUrl = null, thumbnailUrl = null))))
        }
        override suspend fun getCatalogPageWithSettings(board: String, mode: CatalogMode, settings: com.valoser.futacha.shared.model.CatalogFetchSettings): CatalogPageContent =
            getCatalogPage(board, mode)
        override suspend fun getCatalogPage(board: String, mode: CatalogMode): CatalogPageContent = CatalogPageContent(emptyList())
    }
    @Before fun prepare() {
        loader = ImageLoader.Builder(rule.activity).build()
        runBlocking {
            stateStore.setBoards(boards)
            stateStore.setHistory(listOf(ThreadHistoryEntry("99", a.id, "existing", "", a.name, a.url, 1, 1)))
        }
    }
    @After fun cleanup() {
        rule.runOnUiThread { rule.activity.setContent {} }; rule.waitForIdle()
        if (::loader.isInitialized) loader.shutdown()
        stateStore.close()
    }
    private fun open(initial: String? = null) {
        threadLink = initial
        rule.setContent {
            // Match RuntimeHost: do not mount FtutterApp with a fabricated empty history.
            // Its initial tab pruning intentionally removes tabs absent from a loaded history.
            val loadedHistory by stateStore.observedHistory.collectAsState<List<ThreadHistoryEntry>, List<ThreadHistoryEntry>?>(null)
            val history = loadedHistory ?: return@setContent
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                FtutterApp(
                    data = FtutterAppData(
                        boards = boards,
                        history = history,
                        preferences = preferences,
                        ngRules = emptyList(),
                        appVersion = "audit",
                        initialThreadDeepLink = threadLink,
                        initialBoardDeepLink = boardLink,
                        externalNotice = null,
                    ),
                    actions = FtutterAppActions(
                        onThreadDeepLinkConsumed = { value ->
                        consumedThreads += value; android.util.Log.i("AuditM62", "thread consumed=$value calls=$calls")
                        if (threadLink == value) threadLink = null
                    },
                        onBoardDeepLinkConsumed = { value -> consumedBoards += value; if (boardLink == value) boardLink = null },
                        onWatchAlertSettingChangeRequested = null,
                        onExternalNoticeShown = {},
                        onArchiveReportEnqueued = { noted += it },
                        onArchiveReportEnabledChanged = {},
                        onRefreshHistory = {},
                        savePreference = { key, value, onAnswer -> preferences = preferences + (key to value); onAnswer(com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written) },
                        editPreference = { key, edit, onAnswer -> onAnswer(edit(preferences[key])?.let { preferences = preferences + (key to it.value); com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written } ?: com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Unchanged) },
                        editPreferenceNow = { key, edit -> edit(preferences[key])?.let { preferences = preferences + (key to it.value); com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written } ?: com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Unchanged },
                    ),
                    parts = FtutterAppParts(
                        repository = repository,
                        stateStore = stateStore,
                        mediaServices = noteStore?.let { com.valoser.futacha.shared.ui.futaber.FutaberMediaServices(it, null, com.valoser.futacha.shared.util.createFileSystem(rule.activity), null) },
                        autoSavedThreadRepository = null,
                        aiInbox = null,
                        mediaHost = { content -> content() },
                    ),
                )
            }
        }
    }
    private fun bodyIsDisplayed(id: String): Boolean {
        val nodes = rule.onAllNodes(hasText("m62-body-$id") and hasAnyAncestor(hasTestTag("ftutter-thread-list")), useUnmergedTree = true)
        return nodes.fetchSemanticsNodes().indices.any { nodes[it].isDisplayed() }
    }
    private fun awaitBody(id: String) = rule.waitUntil(10_000) { bodyIsDisplayed(id) }
    private fun assertBodyDisplayed(id: String) = assertTrue("Body $id must remain visible in the thread list", bodyIsDisplayed(id))
    private fun awaitThreadConsumed(count: Int) = rule.waitUntil(5_000) { consumedThreads.size == count }
    private fun assertExistingDataKept() {
        assertTrue("Existing tab missing: ${parseFtutterTabs(preferences).urls}", parseFtutterTabs(preferences).urls.contains(existingUrl))
        assertTrue(runBlocking { stateStore.history.first() }.any { it.threadId == "99" && it.boardId == a.id })
    }
    @Test fun coldBrowserLinkOpensTheThreadAndRecordsItsTabAndHistory() {
        val raw = "http://MAY.2chan.net/b/res/101.htm?from=browser#r2"
        open(raw); awaitThreadConsumed(1); awaitBody("101")
        assertEquals(listOf(a.url to "101"), calls.toList())
        assertTrue(parseFtutterTabs(preferences).urls.contains("${a.url}res/101.htm"))
        rule.waitUntil(5_000) { runBlocking { stateStore.history.first() }.any { it.threadId == "101" && it.boardId == a.id } }
        assertExistingDataKept()
        Espresso.pressBack()
        rule.onNodeWithTag("ftutter-catalog").assertIsDisplayed()
        assertEquals(a.id, preferences[FtutterKeys.LAST_BOARD])
    }
    @Test fun warmNotificationAndWatchThreadLinksOpenTheirTargetsOnceWithoutReplayingOnRecomposition() {
        open()
        rule.runOnUiThread { threadLink = "${a.url}res/101.htm" }; awaitThreadConsumed(1); awaitBody("101")
        rule.runOnUiThread { threadLink = "${b.url}res/202.htm" }; awaitThreadConsumed(2); awaitBody("202")
        val opened = preferences[FtutterKeys.STATS_OPENED]
        rule.runOnUiThread { preferences = preferences + (FtutterKeys.MEM_SIZE to "201") }
        rule.waitForIdle()
        assertEquals(2, consumedThreads.size)
        assertEquals(opened, preferences[FtutterKeys.STATS_OPENED])
        assertEquals(listOf(a.url to "101", b.url to "202"), calls.toList())
        // The same URL is a new request after its previous request was consumed, without a duplicate tab.
        rule.runOnUiThread { threadLink = "${b.url}res/202.htm" }; awaitThreadConsumed(3); awaitBody("202")
        assertEquals(1, parseFtutterTabs(preferences).urls.count { it == "${b.url}res/202.htm" })
        assertExistingDataKept()
    }
    @Test fun watchBoardSelectionOpensTheCatalogAndKeepsThePreviousThreadTab() {
        open("${a.url}res/101.htm"); awaitBody("101")
        val raw = "http://IMG.2chan.net/b/futaba.php?mode=cat"
        rule.runOnUiThread { boardLink = raw }
        rule.waitUntil(5_000) { consumedBoards.size == 1 }
        rule.onNodeWithTag("ftutter-catalog").assertIsDisplayed()
        assertEquals(b.id, preferences[FtutterKeys.LAST_BOARD])
        assertTrue(parseFtutterTabs(preferences).urls.contains("${a.url}res/101.htm"))
        assertExistingDataKept()
    }
    @Test fun unregisteredAndInvalidLinksExplainTheFailureAndKeepTheOpenThread() {
        open("${a.url}res/101.htm"); awaitThreadConsumed(1); awaitBody("101")
        rule.runOnUiThread { threadLink = "https://may.2chan.net/27/res/303.htm" }
        awaitThreadConsumed(2)
        rule.onNodeWithText("登録していない板です").assertIsDisplayed()
        assertBodyDisplayed("101")
        rule.runOnUiThread { threadLink = "https://evil.example/b/res/404.htm" }
        awaitThreadConsumed(3)
        rule.onNodeWithText("スレッドURLを解釈できませんでした").assertIsDisplayed()
        assertBodyDisplayed("101")
        rule.runOnUiThread { boardLink = "https://evil.example/b/" }
        rule.waitUntil(5_000) { consumedBoards.size == 1 }
        rule.onNodeWithText("板URLを解釈できませんでした").assertIsDisplayed()
        assertBodyDisplayed("101")
        assertEquals(listOf(a.url to "101"), calls.toList())
        assertEquals(listOf(a, b), runBlocking { stateStore.boards.first() })
        assertExistingDataKept()
    }
    /** NAV-02 (owner decision 2026-12-06): an あいもげ thread link said 「スレッドURLを解釈できませんでした」. */
    @Test fun anAimogeBrowserLinkOpensItsThread() {
        com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true
        try {
            val aimoge = BoardSummary("aimoge-aimg", "あいもげ", "test", "https://nijiurachan.net/b/aimg/", "")
            val uuid = "01a1cd5d-1f35-7211-95fd-169bc7e91c39"
            boards = listOf(a, b, aimoge); runBlocking { stateStore.setBoards(boards) }
            open("https://nijiurachan.net/b/aimg/thread/$uuid"); awaitThreadConsumed(1); awaitBody(uuid)
            assertEquals(listOf(aimoge.url to uuid), calls.toList())
            assertExistingDataKept()
        } finally {
            com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = false
        }
    }
    /** 閲覧スレ通知: the same steps note the opened thread once with the shared switch on, and nothing with it off. */
    @Test fun theOpenedThreadIsNotedForTheArchiveOnlyWithTheSharedSwitchOn() {
        val database = "ftutter_viewed_thread_note.db"
        rule.activity.deleteDatabase(database)
        val store = com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore(rule.activity, databaseName = database)
        try {
            runBlocking { store.initialize(); store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "OFF") }
            noteStore = store
            open("${a.url}res/101.htm"); awaitBody("101")
            rule.letTimePass(2_000)
            assertEquals(0, runBlocking { store.archiveReportOutboxStats() }.total)
            assertTrue(noted.isEmpty())
            runBlocking { store.savePreference(ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY, "ON") }
            rule.runOnUiThread { threadLink = "${b.url}res/202.htm" }; awaitBody("202")
            rule.letTimePass(2_000)
            assertEquals(1, runBlocking { store.archiveReportOutboxStats() }.pendingOrRetry)
            assertEquals(1, noted.size)
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            rule.waitForIdle()
            runBlocking { store.closeForTest() }
            rule.activity.deleteDatabase(database)
        }
    }
    @Test fun aLoadedEmptyBoardListReportsTheUnregisteredBoardInsteadOfDiscardingOrWaiting() {
        boards = emptyList(); runBlocking { stateStore.setBoards(emptyList()) }
        open("${a.url}res/101.htm"); awaitThreadConsumed(1)
        rule.onNodeWithText("登録していない板です").assertIsDisplayed()
        assertTrue(calls.isEmpty())
    }
}
