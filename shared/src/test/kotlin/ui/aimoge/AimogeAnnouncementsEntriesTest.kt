package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.board.boards.BoardManagementChromeState
import com.valoser.futacha.shared.ui.board.boards.BoardManagementTopBar
import com.valoser.futacha.shared.ui.board.boards.BoardManagementTopBarCallbacks
import com.valoser.futacha.shared.ui.ftutter.FtutterBoardListScreen
import com.valoser.futacha.shared.ui.futaber.FutaberBoardDrawer
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiSettingsScreen
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The four places 「あいもげの告知」 is opened from: each opens the announcements, and none is there without an あいもげ board. */
@RunWith(RobolectricTestRunner::class)
class AimogeAnnouncementsEntriesTest {
    @get:Rule val compose = createComposeRule()

    private val board = BoardSummary("aimg", "二次元裏", "", "https://nijiurachan.net/b/aimg/", "")
    private val loader = ImageLoader.Builder(ApplicationProvider.getApplicationContext()).build()
    private val asked = mutableListOf<String>()

    @BeforeTest fun on() {
        AimogeAvailability.sitesEnabled = true
        AimogeSharedClient.resetForTest {
            FakeHttp(HttpStack.OkHttp) { request ->
                asked += request.encodedPath
                respond("""{"announcements":[{"id":7,"title":"クイズの告知","bodyMarkdown":"本文"}]}""", 200)
            }.http
        }
    }

    @AfterTest fun off() {
        AimogeAvailability.sitesEnabled = false
        AimogeSharedClient.resetForTest()
        loader.shutdown()
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent { WithTestLastingWork { MaterialTheme {
        CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader, content = content)
    } } }

    private fun opensFrom(tag: String) {
        assertEquals(emptyList(), asked.filter { it == "/announcements" }, "nothing is read before it is asked for")
        compose.onNodeWithTag(tag).performClick()
        compose.waitUntil(5_000) { asked.contains("/announcements") }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("aimoge-announcement-7")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("閉じる").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("aimoge-announcements").assertDoesNotExist()
        assertEquals(1, asked.count { it == "/announcements" })
    }

    private fun futacha(calendar: (() -> Unit)?) = show {
        BoardManagementTopBar(BoardManagementChromeState("ふたちゃ", showsBackButton = false), isMenuExpanded = true,
            BoardManagementTopBarCallbacks({}, {}, {}, {}, {}), onOpenAimogeCalendar = calendar)
    }

    private fun futaber(calendar: (() -> Unit)?) = show {
        FutaberBoardDrawer(listOf(board), null, Modifier.fillMaxSize(), {}, { _, _ -> }, {}, { _, _ -> }, onOpenAimogeCalendar = calendar)
    }

    private fun ftutter(calendar: (() -> Unit)?) = show {
        FtutterBoardListScreen(listOf(board), null, {}, {}, {}, { _, _ -> }, null, {}, {}, onOpenAimogeCalendar = calendar)
    }

    @Test fun futachasBoardMenu() { futacha {}; opensFrom("futacha-aimoge-announcements") }
    @Test fun futabersDrawer() { futaber {}; opensFrom("futaber-aimoge-announcements") }
    @Test fun ftuttersBoardList() { ftutter {}; opensFrom("ftutter-aimoge-announcements") }

    @Test fun futachasBoardMenuWithoutAnAimogeBoard() { futacha(null); compose.onNodeWithTag("futacha-aimoge-announcements").assertDoesNotExist() }
    @Test fun futabersDrawerWithoutAnAimogeBoard() { futaber(null); compose.onNodeWithTag("futaber-aimoge-announcements").assertDoesNotExist() }
    @Test fun ftuttersBoardListWithoutAnAimogeBoard() { ftutter(null); compose.onNodeWithTag("ftutter-aimoge-announcements").assertDoesNotExist() }

    @Test fun toshiakisSettings() {
        val storage = androidCompatibilityStore(com.valoser.futacha.shared.util.JvmFileSystem(java.nio.file.Files.createTempDirectory("announcements").toFile()))
        runBlocking { storage.initialize() }
        try {
            val store = object : ClassicStore by storage {
                override val boards = flowOf(listOf(ClassicBoard("aimg", "二次元裏", "https://nijiurachan.net/b/aimg/", "https://nijiurachan.net/b/aimg/", 0)))
            }
            show { ToshiakiSettingsScreen("root", store, emptyMap(), null, onNavigate = {}, onBack = {}) }
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("compat-settings-list-root")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("compat-settings-list-root").performScrollToNode(hasTestTag("compat-setting-aimogeAnnouncements"))
            opensFrom("compat-setting-aimogeAnnouncements")
        } finally {
            runBlocking { storage.closeForTest() }
        }
    }
}
