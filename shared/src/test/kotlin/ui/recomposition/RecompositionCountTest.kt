package com.valoser.futacha.shared.ui.recomposition

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiApp
import com.valoser.futacha.shared.ui.ftutter.FtutterApp
import com.valoser.futacha.shared.ui.ftutter.FtutterAppActions
import com.valoser.futacha.shared.ui.ftutter.FtutterAppData
import com.valoser.futacha.shared.ui.ftutter.FtutterAppParts
import com.valoser.futacha.shared.ui.futaber.FutaberApp
import com.valoser.futacha.shared.ui.futaber.FutaberMediaServices
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import com.valoser.futacha.shared.util.JvmFileSystem
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Phase 14 stage 1 (design 3-2): the three frozen modes' main screens through fixed steps (start, catalog, thread,
 * a scroll, back), with the composable calls of each step counted by [RecompositionRecorder] and compared with
 * `src/test/recompositions/<mode>.txt`. Stage 5 (grouping the screens' arguments) is compared against these.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class RecompositionCountTest {
    @get:Rule val compose = createComposeRule()

    private val root = Files.createTempDirectory("recompositions").toFile()
    private val store = androidCompatibilityStore(JvmFileSystem(root))
    private val recorder = RecompositionRecorder()
    @Volatile private var closed = false

    @After fun cleanup() {
        recorder.stop()
        compose.waitForIdle()
        closed = true
        store.close()
        root.deleteRecursively()
    }

    private fun waitForTagPrefix(prefix: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(SemanticsMatcher("tag $prefix*") { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun step(name: String) {
        compose.waitForIdle()
        // waitForIdle does not wait for work off the main thread (a thread's posts still arriving): under load that
        // work recomposed inside the next step (futaber's scroll 78 -> 109 in a full check, 2026-12-10). A step ends
        // once nothing has recomposed for 300 ms (at most 5 s).
        val until = System.currentTimeMillis() + 5_000
        var last = recorder.pending()
        var quietSince = System.currentTimeMillis()
        while (System.currentTimeMillis() < until && System.currentTimeMillis() - quietSince < 300) {
            Thread.sleep(50)
            compose.waitForIdle()
            val now = recorder.pending()
            if (now != last) { last = now; quietSince = System.currentTimeMillis() }
        }
        recorder.step(name)
    }

    private fun scrollAndBack(backTo: String) {
        // A semantic scroll by a fixed distance: a swipe flings, and where the fling ends moved the count between runs.
        val lists = compose.onAllNodes(androidx.compose.ui.test.hasScrollAction())
        if (lists.fetchSemanticsNodes().isNotEmpty()) {
            lists.onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 600f) }
        }
        step("scroll")
        androidx.test.espresso.Espresso.pressBack()
        waitForTagPrefix(backTo)
        step("back")
    }

    @Test fun toshiaki() {
        val appState = AppStateStore(FakePlatformStateStorage())
        val boards = listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)
        kotlinx.coroutines.runBlocking {
            store.initialize(); store.importModernBoards(boards); appState.setBoards(boards); appState.setHistory(emptyList())
        }
        val loader = ScreenFixtures.imageLoader()
        recorder.start()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiApp(store = store, repository = ScreenFixtures.repository, stateStore = appState,
                        imageLoader = loader, catalogImageLoader = loader, appVersion = "test", onExitApplication = {})
                }
            }
        }}
        compose.waitUntil(20_000) { compose.onAllNodesWithText(ScreenFixtures.board.url).fetchSemanticsNodes().isNotEmpty() }
        step("boards")
        compose.onNodeWithText(ScreenFixtures.board.url).performClick()
        waitForTagPrefix("compat-catalog-item-")
        step("catalog")
        compose.onAllNodesWithTag("compat-catalog-item-4100").onFirst().performClick()
        waitForTagPrefix("compat-thread-post-")
        step("thread")
        scrollAndBack("compat-catalog-item-")
        recorder.finish("toshiaki")
    }

    @Test fun ftutter() {
        val appState = AppStateStore(FakePlatformStateStorage())
        kotlinx.coroutines.runBlocking {
            appState.setBoards(listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)); appState.setHistory(emptyList())
            // As at an ordinary start: the shared delete key and ふたったー's own already agree. When they do not, the start
            // writes one over the other and the screen runs once more for it (once, not at each start).
            assertTrue(appState.setLastUsedDeleteKey("shot0001"))
        }
        val loader = ScreenFixtures.imageLoader()
        recorder.start()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            var preferences by androidx.compose.runtime.remember { mutableStateOf(mapOf("compat.ftutter.deleteKey" to "shot0001")) }
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                FtutterApp(
                    data = FtutterAppData(
                        boards = listOf(ScreenFixtures.board, ScreenFixtures.secondBoard),
                        history = emptyList(),
                        preferences = preferences,
                        ngRules = emptyList(),
                        appVersion = "test",
                        initialThreadDeepLink = null,
                        initialBoardDeepLink = null,
                        externalNotice = null,
                    ),
                    actions = FtutterAppActions(
                        onThreadDeepLinkConsumed = {},
                        onBoardDeepLinkConsumed = {},
                        onWatchAlertSettingChangeRequested = null,
                        onExternalNoticeShown = {},
                        onArchiveReportEnqueued = null,
                        onArchiveReportEnabledChanged = {},
                        onRefreshHistory = {},
                        savePreference = { key, value, onAnswer -> preferences = preferences + (key to value); onAnswer(com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written) },
                        editPreference = { key, edit, onAnswer -> onAnswer(edit(preferences[key])?.let { preferences = preferences + (key to it.value); com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written } ?: com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Unchanged) },
                        editPreferenceNow = { key, edit -> edit(preferences[key])?.let { preferences = preferences + (key to it.value); com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written } ?: com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Unchanged },
                    ),
                    parts = FtutterAppParts(
                        repository = ScreenFixtures.repository,
                        stateStore = appState,
                        mediaServices = null,
                        autoSavedThreadRepository = null,
                        aiInbox = null,
                        mediaHost = { content -> content() },
                    ),
                )
            }
        }}
        waitForTagPrefix("ftutter-board-row")
        step("boards")
        compose.onAllNodesWithTag("ftutter-board-row").onFirst().performClick()
        waitForTagPrefix("ftutter-catalog-item")
        step("catalog")
        compose.onAllNodesWithTag("ftutter-catalog-item").onFirst().performClick()
        waitForTagPrefix("ftutter-thread-list")
        step("thread")
        scrollAndBack("ftutter-catalog-item")
        recorder.finish("ftutter")
    }

    @Test fun futaber() {
        val appState = AppStateStore(FakePlatformStateStorage())
        kotlinx.coroutines.runBlocking {
            store.initialize()
            appState.setBoards(listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)); appState.setHistory(emptyList())
            store.savePreferences(
                mapOf("compat.futaber.lastBoardId" to ScreenFixtures.board.id, "compat.futaber.theme" to "light", "compat.futaber.catalog.displayStyle" to "row1")
            )
        }
        val loader = ScreenFixtures.imageLoader()
        recorder.start()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val boards by appState.boards.collectAsState(emptyList())
            val prefs by store.preferences.collectAsState(emptyMap())
            val ngRules by store.ngRules.collectAsState(emptyList())
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                if (boards.isNotEmpty() && prefs["compat.futaber.lastBoardId"] != null) FutaberApp(
                    boards = boards, history = emptyList(), repository = ScreenFixtures.repository, stateStore = appState,
                    preferences = prefs, ngRules = ngRules,
                    savePreference = { key, value -> if (!closed) kotlinx.coroutines.runBlocking { store.savePreference(key, value) } },
                    mediaServices = FutaberMediaServices(store, null, null, null), appVersion = "test"
                )
            }
        }}
        waitForTagPrefix("futaber-catalog-item")
        step("catalog")
        compose.onAllNodesWithTag("futaber-catalog-item").onFirst().performClick()
        waitForTagPrefix("futaber-thread-list")
        step("thread")
        scrollAndBack("futaber-catalog-item")
        recorder.finish("futaber")
    }
}
