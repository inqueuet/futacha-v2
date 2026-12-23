package com.valoser.futacha.shared.ui.screenshot

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.FutachaApp
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test

/**
 * Phase 14 stage 1 (design 3-1): ふたちゃ's screens that stage 5 touches (the post and input fields) and the ones that
 * share parts with the frozen modes, from [ScreenFixtures]. ふたちゃ may change in Phase 14; these pictures show what
 * changed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class FutachaScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun host(images: Boolean = false) {
        val appState = AppStateStore(FakePlatformStateStorage())
        val boards = listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)
        kotlinx.coroutines.runBlocking {
            appState.setBoards(boards)
            appState.setHistory(emptyList())
        }
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                FutachaApp(
                    stateStore = appState, boardList = boards, history = emptyList(),
                    sharedRepository = if (images) ScreenFixtures.repositoryWithImages else ScreenFixtures.repository
                )
            }
        }}
        waitForText(ScreenFixtures.board.name)
    }

    private fun waitForText(text: String) =
        compose.waitUntil(20_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun boards() {
        host()
        compose.shoot(MODE, "boards")
    }

    private fun openCatalog() {
        compose.onAllNodesWithText(ScreenFixtures.board.name).onFirst().performClick()
        waitForText("見本のスレその一")
    }

    private fun openThread() {
        openCatalog()
        compose.onAllNodesWithText("見本のスレその一", substring = true).onFirst().performClick()
        waitForText("傘を忘れた")
    }

    @Test fun catalog() {
        host()
        openCatalog()
        compose.shoot(MODE, "catalog")
    }

    @Test fun thread() {
        host()
        openThread()
        compose.shoot(MODE, "thread")
    }

    /** Presses the clickable node whose description or text is [label] (the bars label their buttons either way). */
    private fun press(label: String) {
        compose.onAllNodes(SemanticsMatcher("button $label") { node ->
            node.config.contains(SemanticsActions.OnClick) && (
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true ||
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true)
        }).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    @Test fun globalSettings() {
        host()
        press("設定")
        compose.shoot(MODE, "settings")
    }

    @Test fun newThreadForm() {
        host()
        openCatalog()
        press("スレッド作成")
        compose.shoot(MODE, "post-new-thread")
    }

    @Test fun catalogModeMenu() {
        host()
        openCatalog()
        press("モード")
        compose.shoot(MODE, "menu-catalog-mode")
    }

    @Test fun catalogSettingsMenu() {
        host()
        openCatalog()
        press("設定")
        compose.shoot(MODE, "menu-catalog-settings")
    }

    @Test fun replyForm() {
        host()
        openThread()
        press("返信")
        compose.shoot(MODE, "post-reply")
    }

    @Test fun threadSettingsMenu() {
        host()
        openThread()
        press("設定")
        compose.shoot(MODE, "menu-thread-settings")
    }

    @Test fun threadFilter() {
        host()
        openThread()
        press("レスフィルター")
        compose.shoot(MODE, "thread-filter")
    }

    // No pictures here: ふたちゃ builds its own image loaders inside FutachaApp, so the fixture loader is not used and
    // the thumbnails stay placeholders. Listed as 未検証 in docs/v2-phase14-result.md (3-1).

    private companion object {
        const val MODE = "futacha"
    }
}
