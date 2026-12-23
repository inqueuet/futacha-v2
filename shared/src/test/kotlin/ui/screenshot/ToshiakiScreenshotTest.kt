package com.valoser.futacha.shared.ui.screenshot

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiApp
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.util.JvmFileSystem
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files
import kotlin.test.Test

/**
 * Phase 14 stage 1 (design 3-1): としあき(仮)'s main screens as whole-screen pictures, from [ScreenFixtures]. Frozen
 * mode: a difference here is a visible change (design 1-5).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class ToshiakiScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val root = Files.createTempDirectory("toshiaki-shot").toFile()
    private val store = androidCompatibilityStore(JvmFileSystem(root))

    @After fun cleanup() {
        compose.waitForIdle()
        store.close()
        root.deleteRecursively()
    }

    private fun host(preferences: Map<String, String> = emptyMap(), images: Boolean = false) {
        val appState = AppStateStore(FakePlatformStateStorage())
        val boards = listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)
        kotlinx.coroutines.runBlocking {
            store.initialize()
            store.importModernBoards(boards)
            appState.setBoards(boards)
            appState.setHistory(emptyList())
            if (preferences.isNotEmpty()) store.savePreferences(preferences)
        }
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiApp(store = store, repository = if (images) ScreenFixtures.repositoryWithImages else ScreenFixtures.repository, stateStore = appState,
                        imageLoader = loader, catalogImageLoader = loader, appVersion = "test", onExitApplication = {})
                }
            }
        }}
        waitForText(ScreenFixtures.board.url)
    }

    private fun waitForText(text: String) =
        compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForTagPrefix(prefix: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("tag $prefix*") { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openCatalog() {
        compose.onNodeWithText(ScreenFixtures.board.url).performClick()
        waitForTagPrefix("compat-catalog-item-")
    }

    @Test fun boards() {
        host()
        compose.shoot(MODE, "boards")
    }

    @Test fun catalog() {
        host()
        openCatalog()
        compose.shoot(MODE, "catalog")
    }

    @Test fun thread() {
        host()
        openCatalog()
        compose.onAllNodesWithTag("compat-catalog-item-4100").onFirst().performClick()
        waitForTagPrefix("compat-thread-post-")
        compose.shoot(MODE, "thread")
    }

    @Test fun drawer() {
        host()
        openCatalog()
        compose.onAllNodesWithContentDescription("ドロワー").onFirst().performClick()
        compose.waitForIdle()
        compose.shoot(MODE, "drawer")
    }

    @Test fun settings() {
        host()
        compose.onAllNodesWithContentDescription("その他").onFirst().performClick()
        waitForText("設定")
        compose.onAllNodesWithText("設定").onFirst().performClick()
        waitForTagPrefix("compat-settings-list-")
        compose.shoot(MODE, "settings")
    }

    private fun settingsPage(row: String, name: String) {
        host()
        compose.onAllNodesWithContentDescription("その他").onFirst().performClick()
        waitForText("設定")
        compose.onAllNodesWithText("設定").onFirst().performClick()
        waitForTagPrefix("compat-settings-list-")
        compose.onAllNodesWithText(row).onFirst().performClick()
        compose.waitForIdle()
        compose.shoot(MODE, name)
    }

    @Test fun settingsDesign() = settingsPage("デザイン", "settings-design")
    @Test fun settingsControl() = settingsPage("コントロール", "settings-control")
    @Test fun settingsStorage() = settingsPage("ストレージ", "settings-storage")
    @Test fun settingsPatrol() {
        host()
        compose.onAllNodesWithContentDescription("その他").onFirst().performClick()
        waitForText("設定")
        compose.onAllNodesWithText("設定").onFirst().performClick()
        waitForTagPrefix("compat-settings-list-")
        // The 巡回管理 dialog never lets Compose go idle under Robolectric (60 s without idle; cause not found yet, to be
        // checked on a device in the 3-2 records), so the clock is stepped by hand: 60 frames with the main loop run
        // between them, then the whole screen (the dialog is its own window) is pictured.
        compose.mainClock.autoAdvance = false
        compose.onAllNodesWithText("巡回管理").onFirst().performClick()
        repeat(60) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        com.github.takahirom.roborazzi.captureScreenRoboImage("src/test/screenshots/$MODE/settings-patrol.png")
    }
    @Test fun settingsCatalogScreen() = settingsPage("カタログ画面", "settings-catalog")
    @Test fun settingsThreadScreen() = settingsPage("スレッド画面", "settings-thread")

    @Test fun boardMenu() {
        host()
        compose.onAllNodesWithContentDescription("その他").onFirst().performClick()
        waitForText("設定")
        compose.shoot(MODE, "menu-boards")
    }

    /** Toolbar buttons may sit past the toolbar's visible end, so they are pressed through their click action. */
    private fun command(name: String) {
        compose.onAllNodesWithTag("compat-toolbar-command-$name").onFirst()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun catalogCommand(name: String, picture: String) {
        host()
        openCatalog()
        command(name)
        compose.shoot(MODE, picture)
    }

    @Test fun newThreadForm() = catalogCommand("post", "post-new-thread")
    @Test fun catalogSort() = catalogCommand("sort", "menu-catalog-sort")
    @Test fun catalogSearch() = catalogCommand("search", "catalog-search")
    @Test fun catalogOther() = catalogCommand("other", "menu-catalog")
    @Test fun history() = catalogCommand("history", "history")
    @Test fun openTabs() = catalogCommand("tabs", "tabs")
    @Test fun patrolResults() = catalogCommand("watcher", "patrol-results")

    private fun openThread() {
        host()
        openCatalog()
        compose.onAllNodesWithTag("compat-catalog-item-4100").onFirst().performClick()
        waitForTagPrefix("compat-thread-post-")
    }

    private fun threadCommand(name: String, picture: String) {
        openThread()
        command(name)
        compose.shoot(MODE, picture)
    }

    @Test fun replyForm() = threadCommand("post", "post-reply")
    @Test fun threadExtract() = threadCommand("extract", "menu-thread-extract")
    @Test fun threadOther() = threadCommand("other", "menu-thread")
    @Test fun threadSearch() = threadCommand("search", "thread-search")

    @Test fun postLongPress() {
        openThread()
        // In this mode a long press on a post with nothing to pick out shows a short-lived notice. It is pictured while
        // shown: the clock stops as soon as the notice is there (it went away at different moments between runs).
        compose.onAllNodesWithTag("compat-thread-post-410002").onFirst().performTouchInput { longClick() }
        waitForText("抽出する要素が見つかりません")
        compose.mainClock.autoAdvance = false
        compose.onRoot().captureRoboImage("src/test/screenshots/$MODE/post-long-press.png")
    }

    // Pictures: made-up images from ScreenFixtures (nothing is fetched).
    @Test fun catalogWithImages() {
        host(images = true)
        openCatalog()
        compose.shoot(MODE, "images-catalog")
    }

    private fun openImageThread() {
        host(images = true)
        openCatalog()
        compose.onAllNodesWithTag("compat-catalog-item-4100").onFirst().performClick()
        waitForTagPrefix("compat-thread-post-")
    }

    @Test fun threadWithImages() {
        openImageThread()
        compose.shoot(MODE, "images-thread")
    }

    @Test fun viewer() {
        openImageThread()
        // The thumbnail's tag ("...-ready" once drawn) is merged into its post row, so it is looked up unmerged.
        waitForTagPrefix("compat-thread-thumbnail-410000-ready")
        compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("first thumbnail") { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag) == "compat-thread-thumbnail-410000-ready"
        }, useUnmergedTree = true).onFirst().performClick()
        waitForTagPrefix("compat-viewer-image-page")
        compose.shoot(MODE, "viewer")
    }

    @Test fun gallery() {
        openImageThread()
        command("gallery")
        waitForTagPrefix("compat-gallery-item-")
        compose.shoot(MODE, "gallery")
    }

    private companion object {
        const val MODE = "toshiaki"
    }
}
