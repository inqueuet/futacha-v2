package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicDroppedCatalogItem
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.ftutter.FtutterBrightness
import com.valoser.futacha.shared.ui.ftutter.FtutterCatalogHolder
import com.valoser.futacha.shared.ui.ftutter.FtutterCatalogScreen
import com.valoser.futacha.shared.ui.ftutter.FtutterTheme
import com.valoser.futacha.shared.ui.futaber.FutaberCatalogDisplayStyle
import com.valoser.futacha.shared.ui.futaber.FutaberCatalogScreen
import com.valoser.futacha.shared.ui.futaber.FutaberTheme
import com.valoser.futacha.shared.ui.futaber.FutaberThemeMode
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The catalogs of ふたばー風 and ふたったー風 open the list of the isolated threads, and one of them opens from it. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class IsolatedThreadsMenuTest {
    @get:Rule val compose = createComposeRule()
    private val root = Files.createTempDirectory("isolated-menu").toFile()
    private lateinit var store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
    private val board = BoardSummary("may", "may", "", "https://may.2chan.net/b/", "")
    private val opened = mutableListOf<String>()

    private fun item(id: Int) = CatalogItem("$id", "https://may.2chan.net/b/res/$id.htm", "題$id", null, null, replyCount = 1)

    private val site = object : BoardRepository by FakeBoardRepository() {
        override suspend fun getCatalogPageWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) =
            CatalogPageContent(listOf(item(9)))
    }
    private val left get() = leftThreadsBoardOf(board, store, site)

    /** Called in each test: the store is named after the test that makes it. */
    private fun aThreadWasIsolatedAndOneFell() = runBlocking {
        store = androidCompatibilityStore(JvmFileSystem(root))
        store.initialize()
        val _ = store.importModernBoards(listOf(board))
        store.savePreference(TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY, "ON")
        val target = checkNotNull(left)
        store.recordDroppedCatalogItems(target.boardKey, listedThreadIds = setOf("9"), dropped = listOf(
            ClassicDroppedCatalogItem(target.boardKey, item(5), 2_000, 1_000, ClassicCatalogDroppedClass.ISOLATED),
            ClassicDroppedCatalogItem(target.boardKey, item(1).copy(title = "題1"), 2_000, 1_000, ClassicCatalogDroppedClass.DIE),
        ))
    }

    @After fun cleanup() { compose.waitForIdle(); if (::store.isInitialized) store.close(); val _ = root.deleteRecursively() }

    private fun show(content: @Composable () -> Unit) {
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme { content() }
            }
        } }
    }

    private fun waitForTag(tag: String) = compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun openTheIsolatedOne() {
        compose.waitUntil(20_000) { compose.onAllNodes(hasText("題5", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("題1").assertCountEquals(0)
        compose.onAllNodes(hasText("題5", substring = true)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(listOf("5"), opened)
        compose.onAllNodes(hasText("題5", substring = true)).assertCountEquals(0)
    }

    private fun futaber(leftThreads: LeftThreadsBoard?) = show { FutaberTheme(FutaberThemeMode.Light) {
        FutaberCatalogScreen(board, site, FutaberCatalogDisplayStyle.Row1, CatalogMode.Catalog, {}, {}, {}, {}, {}, {}, 0,
            onOpenThread = { opened += it.id }, leftThreads = leftThreads)
    } }

    private fun ftutter(leftThreads: LeftThreadsBoard?) = show { FtutterTheme(null, FtutterBrightness.LIGHT) {
        FtutterCatalogScreen(board, listOf(board), site, emptyList(), emptyMap(), FtutterCatalogHolder(),
            { _, _ -> }, { _, _, _ -> }, {}, {}, {}, { opened += it.id }, {}, {}, {}, {}, leftThreads = leftThreads)
    } }

    /** ふたったー風's own additions are folded away in the menu. */
    private fun openTheFoldedMenu() {
        waitForTag("ftutter-catalog-tool-menu")
        compose.onNodeWithTag("ftutter-catalog-tool-menu").performClick()
        waitForTag("ftutter-catalog-menu-more")
        compose.onNodeWithTag("ftutter-catalog-menu-more").performClick()
        waitForTag("ftutter-catalog-viewed-first")
    }

    @Test fun futaberOpensItFromTheRefreshSheet() {
        aThreadWasIsolatedAndOneFell()
        futaber(left)
        waitForTag("futaber-refresh")
        compose.onNodeWithTag("futaber-refresh").performSemanticsAction(SemanticsActions.OnLongClick)
        waitForTag("futaber-action-catalog-isolated")
        compose.onNodeWithTag("futaber-action-catalog-isolated").performClick()
        openTheIsolatedOne()
    }

    @Test fun ftutterOpensItFromTheMenu() {
        aThreadWasIsolatedAndOneFell()
        ftutter(left)
        openTheFoldedMenu()
        waitForTag("ftutter-catalog-menu-isolated")
        compose.onNodeWithTag("ftutter-catalog-menu-isolated").performClick()
        openTheIsolatedOne()
    }

    @Test fun aBoardWithoutIsolatedThreadsOffersNothingInFtutter() {
        ftutter(null)
        openTheFoldedMenu()
        compose.onAllNodesWithTag("ftutter-catalog-menu-isolated").assertCountEquals(0)
    }

    @Test fun aBoardWithoutIsolatedThreadsOffersNothingInFutaber() {
        futaber(null)
        waitForTag("futaber-refresh")
        compose.onNodeWithTag("futaber-refresh").performSemanticsAction(SemanticsActions.OnLongClick)
        waitForTag("futaber-sheet-items")
        compose.onAllNodesWithTag("futaber-action-catalog-isolated").assertCountEquals(0)
    }
}
