package com.valoser.futacha.shared.ui.screenshot

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.ftutter.FtutterApp
import com.valoser.futacha.shared.ui.ftutter.FtutterAppActions
import com.valoser.futacha.shared.ui.ftutter.FtutterAppData
import com.valoser.futacha.shared.ui.ftutter.FtutterAppParts
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test

/**
 * Phase 14 stage 1 (design 3-1): ふたったー風's main screens as whole-screen pictures, from [ScreenFixtures]. Frozen
 * mode: a difference here is a visible change (design 1-5). The settings live in memory, as the device tests do.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class FtutterScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun host(extra: Map<String, String> = emptyMap(), images: Boolean = false) {
        val appState = AppStateStore(FakePlatformStateStorage())
        kotlinx.coroutines.runBlocking {
            appState.setBoards(listOf(ScreenFixtures.board, ScreenFixtures.secondBoard))
            appState.setHistory(emptyList())
        }
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            // A fixed delete key: without one the app makes a random key at its first start (shown in the network settings).
            var preferences by androidx.compose.runtime.remember { mutableStateOf(mapOf("compat.ftutter.deleteKey" to "shot0001") + extra) }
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
                        repository = if (images) ScreenFixtures.repositoryWithImages else ScreenFixtures.repository,
                        stateStore = appState,
                        mediaServices = null,
                        autoSavedThreadRepository = null,
                        aiInbox = null,
                        mediaHost = { content -> content() },
                    ),
                )
            }
        }}
        waitForTag("ftutter-board-row")
    }

    private fun waitForTag(tag: String) =
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun openCatalog() {
        compose.onAllNodesWithTag("ftutter-board-row").onFirst().performClick()
        waitForTag("ftutter-catalog-item")
    }

    @Test fun boards() {
        host()
        compose.shoot(MODE, "boards")
    }

    @Test fun boardsDark() {
        host(mapOf("compat.ftutter.themeMode" to "1"))
        compose.shoot(MODE, "boards-dark")
    }

    @Test fun boardsBlack() {
        host(mapOf("compat.ftutter.themeMode" to "2"))
        compose.shoot(MODE, "boards-black")
    }

    @Test fun catalog() {
        host()
        openCatalog()
        compose.shoot(MODE, "catalog")
    }

    @Test fun catalogDark() {
        host(mapOf("compat.ftutter.themeMode" to "1"))
        openCatalog()
        compose.shoot(MODE, "catalog-dark")
    }

    @Test fun thread() {
        host()
        openCatalog()
        compose.onAllNodesWithTag("ftutter-catalog-item").onFirst().performClick()
        waitForTag("ftutter-thread-list")
        compose.shoot(MODE, "thread")
    }

    @Test fun settings() {
        host()
        compose.onNodeWithTag("ftutter-open-settings").performClick()
        // The settings' first page is a list of rows tagged "ftutter-settings-<page>".
        compose.waitUntil(20_000) {
            compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("a settings page row") { node ->
                node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith("ftutter-settings-") == true
            }).fetchSemanticsNodes().isNotEmpty()
        }
        compose.shoot(MODE, "settings")
    }

    private fun settingsPage(page: String) {
        host()
        compose.onNodeWithTag("ftutter-open-settings").performClick()
        waitForTag("ftutter-settings-$page")
        compose.onNodeWithTag("ftutter-settings-$page").performClick()
        compose.waitForIdle()
        compose.shoot(MODE, "settings-$page")
    }

    @Test fun settingsDesign() = settingsPage("design")
    @Test fun settingsCatalog() = settingsPage("catalog")
    @Test fun settingsThread() = settingsPage("thread")
    @Test fun settingsTabDrawer() = settingsPage("tab-drawer")
    @Test fun settingsNg() = settingsPage("ng")
    @Test fun settingsNetwork() = settingsPage("network")

    private fun catalogTool(tool: String, name: String) = catalogTag("ftutter-catalog-tool-$tool", name)

    private fun catalogTag(tag: String, name: String) {
        host()
        openCatalog()
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
        compose.shoot(MODE, name)
    }

    // The order button is not on the default toolbar; the order chooser beside it ("カタ▾") opens the same list.
    @Test fun catalogOrderMenu() = catalogTag("ftutter-catalog-order", "menu-catalog-order")
    @Test fun catalogMenu() = catalogTool("menu", "menu-catalog")
    @Test fun catalogDrawer() = catalogTool("drawer", "drawer")
    @Test fun catalogSearch() = catalogTool("search", "catalog-search")
    @Test fun newThreadForm() = catalogTool("edit", "post-new-thread")

    private fun threadTool(tool: String, name: String) {
        host()
        openCatalog()
        compose.onAllNodesWithTag("ftutter-catalog-item").onFirst().performClick()
        waitForTag("ftutter-thread-list")
        compose.onNodeWithTag("ftutter-thread-tool-$tool").performClick()
        compose.waitForIdle()
        compose.shoot(MODE, name)
    }

    @Test fun replyForm() = threadTool("edit", "post-reply")
    @Test fun threadMenu() = threadTool("menu", "menu-thread")
    @Test fun threadTree() = threadTool("tree", "thread-tree")

    // Pictures: made-up images from ScreenFixtures (nothing is fetched).
    @Test fun catalogWithImages() {
        host(images = true)
        openCatalog()
        compose.shoot(MODE, "images-catalog")
    }

    private fun openImageThread() {
        host(images = true)
        openCatalog()
        compose.onAllNodesWithTag("ftutter-catalog-item").onFirst().performClick()
        waitForTag("ftutter-thread-list")
    }

    @Test fun threadWithImages() {
        openImageThread()
        compose.shoot(MODE, "images-thread")
    }

    @Test fun viewer() {
        openImageThread()
        compose.onAllNodesWithTag("ftutter-post-image").onFirst().performClick()
        waitForTag("ftutter-viewer")
        compose.shoot(MODE, "viewer")
    }

    @Test fun gallery() {
        openImageThread()
        compose.onNodeWithTag("ftutter-thread-tool-collection").performClick()
        waitForTag("ftutter-gallery")
        compose.shoot(MODE, "gallery")
    }

    private companion object {
        const val MODE = "ftutter"
    }
}
