package com.valoser.futacha.shared.ui.screenshot

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.futaber.FutaberApp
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
 * Phase 14 stage 1 (design 3-1): ふたばー風's main screens as whole-screen pictures, from [ScreenFixtures]. ふたばー風 is
 * frozen: from here on a difference in these pictures is a visible change, allowed only on the approved list
 * (design 1-5). Record: tools/dev/g.sh :shared:testDebugUnitTest --tests '*FutaberScreenshotTest' -Pfutacha.screenshots=record
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class FutaberScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val root = Files.createTempDirectory("futaber-shot").toFile()
    private val store = androidCompatibilityStore(JvmFileSystem(root))

    // The thread screen keeps saving its tab after the picture; once the test ends those writes are dropped instead
    // of failing on the closed store (they are not part of what is pictured).
    @Volatile private var closed = false

    @After fun cleanup() {
        compose.waitForIdle()
        closed = true
        store.close()
        root.deleteRecursively()
    }

    private fun host(preferences: Map<String, String> = emptyMap(), images: Boolean = false) {
        val appState = AppStateStore(FakePlatformStateStorage())
        kotlinx.coroutines.runBlocking {
            store.initialize()
            appState.setBoards(listOf(ScreenFixtures.board, ScreenFixtures.secondBoard))
            appState.setHistory(emptyList())
            store.savePreferences(
                mapOf(
                    "compat.futaber.lastBoardId" to ScreenFixtures.board.id,
                    "compat.futaber.theme" to "light",
                    "compat.futaber.catalog.displayStyle" to "row1"
                ) + preferences
            )
        }
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val boards by appState.boards.collectAsState(emptyList())
            val prefs by store.preferences.collectAsState(emptyMap())
            val ngRules by store.ngRules.collectAsState(emptyList())
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                if (boards.isNotEmpty() && prefs["compat.futaber.lastBoardId"] != null) FutaberApp(
                    boards = boards, history = emptyList(), repository = if (images) ScreenFixtures.repositoryWithImages else ScreenFixtures.repository, stateStore = appState,
                    preferences = prefs, ngRules = ngRules,
                    savePreference = { key, value -> if (!closed) kotlinx.coroutines.runBlocking { store.savePreference(key, value) } },
                    mediaServices = com.valoser.futacha.shared.ui.futaber.FutaberMediaServices(store, null, null, null), appVersion = "test"
                )
            }
        }}
        waitForTag("futaber-catalog-item")
    }

    private fun waitForTag(tag: String) =
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    @Test fun catalogRows() {
        host()
        compose.shoot(MODE, "catalog-row1")
    }

    @Test fun catalogTwoLineRows() {
        host(mapOf("compat.futaber.catalog.displayStyle" to "row2"))
        compose.shoot(MODE, "catalog-row2")
    }

    @Test fun catalogGrid() {
        host(mapOf("compat.futaber.catalog.displayStyle" to "grid3"))
        compose.shoot(MODE, "catalog-grid3")
    }

    @Test fun catalogDark() {
        host(mapOf("compat.futaber.theme" to "dark"))
        compose.shoot(MODE, "catalog-dark")
    }

    @Test fun catalogFutabaColours() {
        host(mapOf("compat.futaber.theme" to "futaba"))
        compose.shoot(MODE, "catalog-futaba")
    }

    @Test fun boardDrawer() {
        host()
        compose.onNodeWithContentDescription("板一覧を開く").performClick()
        waitForTag("futaber-drawer")
        compose.shoot(MODE, "drawer")
    }

    @Test fun thread() {
        host()
        compose.onAllNodesWithTag("futaber-catalog-item").onFirst().performClick()
        waitForTag("futaber-thread-list")
        compose.shoot(MODE, "thread")
    }

    @Test fun settings() {
        host()
        compose.onNodeWithContentDescription("設定").performClick()
        waitForTag("futaber-settings")
        compose.shoot(MODE, "settings")
    }

    private fun settingsPage(row: String, name: String) {
        host()
        compose.onNodeWithContentDescription("設定").performClick()
        waitForTag("futaber-settings")
        compose.onAllNodesWithText(row).onFirst().performClick()
        compose.waitForIdle()
        compose.shoot(MODE, name)
    }

    @Test fun settingsTheme() = settingsPage("テーマ", "settings-theme")
    @Test fun settingsCatalog() = settingsPage("カタログ", "settings-catalog")
    @Test fun settingsThread() = settingsPage("スレッド", "settings-thread")
    @Test fun settingsGesture() = settingsPage("ジェスチャー", "settings-gesture")
    @Test fun settingsNg() = settingsPage("NG", "settings-ng")

    private fun catalogButton(tag: String, name: String) {
        host()
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
        compose.shoot(MODE, name)
    }

    @Test fun displayStyleMenu() = catalogButton("futaber-display-style", "menu-display-style")
    @Test fun sortMenu() = catalogButton("futaber-sort", "menu-sort")
    @Test fun catalogSearch() = catalogButton("futaber-search", "catalog-search")
    @Test fun historyAndTabs() = catalogButton("futaber-manage", "history-and-tabs")

    @Test fun newThreadForm() {
        host()
        compose.onNodeWithTag("futaber-create-thread").performClick()
        waitForTag("futaber-post-screen")
        // The catalog shows faintly through the form: its page is 96 % opaque (FutaberPostScreen), not a half-done slide.
        compose.shoot(MODE, "post-new-thread")
    }

    @Test fun postActions() {
        host()
        compose.onAllNodesWithTag("futaber-catalog-item").onFirst().performClick()
        waitForTag("futaber-thread-list")
        compose.onAllNodesWithText("傘を忘れた").onFirst().performTouchInput { longClick() }
        waitForTag("futaber-post-actions")
        compose.shoot(MODE, "post-actions")
    }

    // Pictures: made-up images from ScreenFixtures (nothing is fetched).
    @Test fun catalogWithImages() {
        host(images = true)
        compose.shoot(MODE, "images-catalog-row1")
    }

    @Test fun catalogGridWithImages() {
        host(mapOf("compat.futaber.catalog.displayStyle" to "grid3"), images = true)
        compose.shoot(MODE, "images-catalog-grid3")
    }

    private fun openImageThread() {
        host(images = true)
        compose.onAllNodesWithTag("futaber-catalog-item").onFirst().performClick()
        waitForTag("futaber-thread-list")
    }

    @Test fun threadWithImages() {
        openImageThread()
        compose.shoot(MODE, "images-thread")
    }

    @Test fun viewer() {
        openImageThread()
        compose.onAllNodesWithTag("futaber-post-image").onFirst().performClick()
        waitForTag("futaber-viewer")
        compose.shoot(MODE, "viewer")
    }

    private companion object {
        const val MODE = "futaber"
    }
}
