package com.valoser.futacha.shared.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.board.ProvideFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.catalog.CatalogListItem
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_CATALOG_VIEW_MODE_STORAGE_KEY
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiApp
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** The setting reaches the drawn list: in both modes the picture, and nothing narrower than it, grows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class CatalogListPictureDrawnTest {
    @get:Rule val compose = createComposeRule()
    private val root = Files.createTempDirectory("list-picture").toFile()
    private lateinit var store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

    @After fun cleanup() { compose.waitForIdle(); store.close(); root.deleteRecursively() }

    private fun prepare(scale: String?) = runBlocking {
        store = androidCompatibilityStore(JvmFileSystem(root))
        store.initialize()
        store.importModernBoards(listOf(ScreenFixtures.board))
        store.savePreferences(buildMap {
            put(TOSHIAKI_CATALOG_VIEW_MODE_STORAGE_KEY, "1")
            scale?.let { put(classicPreferenceStorageKey("catalog", CatalogListPictureScale.KEY), it) }
        })
    }

    private fun futachaPicture(scale: String?): Dp {
        prepare(scale)
        val loader = ScreenFixtures.imageLoader()
        val item = CatalogItem("1", ScreenFixtures.board.url + "res/1.htm", "長い題名のスレッド".repeat(4), ScreenFixtures.board.url + "cat/1.jpg", null, replyCount = 5)
        compose.setContent { WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme { ProvideFutachaSharedFeatures(store, null, null, null, null, "test") {
                    Column { CatalogListItem(item, null, null, false, emptyList(), {}) }
                } }
            }
        } }
        val picture = compose.onAllNodes(SemanticsMatcher("the picture") {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.isNotEmpty() == true
        }, useUnmergedTree = true)
        compose.waitUntil(20_000) { picture.fetchSemanticsNodes().isNotEmpty() }
        return picture.onFirst().getUnclippedBoundsInRoot().height
    }

    private fun toshiakiRow(scale: String?): Dp {
        prepare(scale)
        val appState = AppStateStore(FakePlatformStateStorage())
        runBlocking { appState.setBoards(listOf(ScreenFixtures.board)); appState.setHistory(emptyList()) }
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiApp(store = store, repository = ScreenFixtures.repositoryWithImages, stateStore = appState,
                        imageLoader = loader, catalogImageLoader = loader, appVersion = "test", onExitApplication = {})
                }
            }
        } }
        compose.waitUntil(20_000) { compose.onAllNodesWithText(ScreenFixtures.board.url).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(ScreenFixtures.board.url).performClick()
        val row = compose.onAllNodesWithTag("compat-catalog-item-4100", useUnmergedTree = true)
        compose.waitUntil(20_000) { row.fetchSemanticsNodes().isNotEmpty() }
        return row.onFirst().getUnclippedBoundsInRoot().height
    }

    private fun about(expected: Dp, found: Dp) = assertTrue(abs((expected - found).value) < 1f, "expected $expected, found $found")

    @Test fun futachaStandard() = about(72.dp, futachaPicture(null))
    @Test fun futachaDouble() = about(144.dp, futachaPicture("200"))

    @Test fun toshiakiStandard() = assertTrue(toshiakiRow(null) in 60.dp..80.dp)
    @Test fun toshiakiDouble() = assertTrue(toshiakiRow("200") in 120.dp..165.dp)
}
