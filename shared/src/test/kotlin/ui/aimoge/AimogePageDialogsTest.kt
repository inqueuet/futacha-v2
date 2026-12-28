package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.network.aimoge.AimogeChessPosition
import com.valoser.futacha.shared.network.aimoge.AimogePage
import com.valoser.futacha.shared.network.aimoge.AimogePages
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.WithTestLastingWork
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The windows of what あいもげ tells beside its posts: an AI's summary, a chess board, a board's rules and its readers. */
@RunWith(RobolectricTestRunner::class)
class AimogePageDialogsTest {
    @get:Rule val compose = createComposeRule()

    private val asked = CopyOnWriteArrayList<String>()
    private val thread = "01a1ec77-e5c3-77af-aa69-5c17dac1aad4"
    @Volatile private var failing = false

    @BeforeTest fun on() {
        AimogeAvailability.sitesEnabled = true
        AimogeSharedClient.resetForTest {
            FakeHttp(HttpStack.OkHttp) { request ->
                asked += request.method + " " + request.encodedPath
                if (failing) respond("""{"error":{"code":"DOWN","message":"休み"}}""", 503)
                else respond(when (request.encodedPath) {
                    "/boards" -> """{"boards":[{"slug":"aimg","boardName":"二次元裏"},{"slug":"cat","boardName":"ねこ"}]}"""
                    "/boards/cat/terms" -> """{"slug":"cat","termsMarkdown":"### 禁止事項\n\n- 連投","promptVersion":1}"""
                    "/board-stats" -> """{"generatedAt":"2026-12-27T00:00:00Z","boards":[{"slug":"cat","boardName":"ねこ","posts":{"lastHour":12,"last24Hours":340},"threads":{"lastHour":1,"last24Hours":20}}]}"""
                    "/archive/cat/storage" -> """{"usedBytes":2000000,"limitBytes":8000000,"remainingBytes":6000000,"usageRatio":0.25}"""
                    "/online-users" -> """{"count":1295,"windowSec":1800}"""
                    else -> """{"aiTitle":{"text":"題名です"},"aiSummary":{"text":"要約です"},"newPosts":[],"postStates":[]}"""
                }, 200)
            }.http
        }
    }

    @AfterTest fun off() {
        AimogeAvailability.sitesEnabled = false
        AimogeSharedClient.resetForTest()
        AimogePages.open.value?.let(AimogePages::close)
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent { WithTestLastingWork { MaterialTheme(content = content) } }
    private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun theSummaryIsReadWhenItIsOpenedAndAgainWhenAsked() {
        failing = true
        var closed = 0
        show { AimogePageDialog(AimogePage.AiSummary("aimg", thread)) { closed++ } }
        waitFor("再読み込み")
        failing = false
        compose.onNodeWithText("再読み込み").performClick()
        waitFor("要約です")
        compose.onNodeWithText("題名です").assertExists()
        assertEquals(List(asked.size) { "GET /threads/$thread/state" }, asked.toList())
        compose.onNodeWithText("閉じる").performClick()
        assertEquals(1, closed)
    }

    @Test fun theBoardSaysEverySquareAndWhoseTurnItIs() {
        val board = checkNotNull(AimogeChessPosition.START.play("e4"))
        show { AimogePageDialog(AimogePage.Chess(board.squares, board.whiteToMove)) {} }
        compose.onNodeWithText("黒の番").assertExists()
        for (square in listOf("e4 白のポーン", "e2 空き", "a8 黒のルーク", "h1 白のルーク", "d8 黒のクイーン", "e1 白のキング"))
            compose.onNodeWithContentDescription(square, useUnmergedTree = true).assertExists()
        assertEquals(emptyList(), asked.toList(), "the link holds the board")
    }

    @Test fun aBoardsRulesAndReadersAreReadWhenItIsChosen() {
        show { AimogeBoardInfoDialog {} }
        waitFor("ねこ")
        assertEquals(listOf("GET /boards"), asked.toList())
        compose.onNodeWithTag("aimoge-board-info-cat").performClick()
        waitFor("直近30分に見ていた人：およそ1295人"); waitFor("禁止事項\n\n・連投")
        waitFor("書き込み：直近1時間に12件、24時間に340件（スレ立て20件）")
        waitFor("過去ログの容量：2.0MB / 8.0MB（25.0%）")
        assertEquals(setOf("GET /boards", "GET /online-users", "GET /board-stats", "GET /archive/cat/storage", "GET /boards/cat/terms"), asked.toSet())
        compose.onNodeWithText("戻る").performClick()
        waitFor("二次元裏")
        assertEquals("見ていた人：およそ3人", aimogeOnlineUsersLabel(3, 0.0))
        assertEquals("書き込みの数は分かりません", aimogeBoardStatsLabel(1, null, 2))
        assertEquals("人数は分かりません", aimogeOnlineUsersLabel(null, 1800.0))
    }

    @Test fun theNoticesWindowOpensTheBoardsRules() {
        show { AimogeAnnouncementsDialog(onDismiss = {}, loader = { _, _ -> """{"announcements":[]}""" }) }
        compose.onNodeWithTag("aimoge-board-info-open").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("aimoge-board-info")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun theNoticesWindowOpensTheBoardsTogether() {
        show { AimogeAnnouncementsDialog(onDismiss = {}, loader = { _, _ -> """{"announcements":[]}""" }) }
        compose.onNodeWithTag("aimoge-mix-open-window").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("aimoge-mix")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun closingAPageLeavesTheOneOpenedSince() {
        val first = AimogePage.AiSummary("aimg", thread)
        val second = AimogePage.AiSummary("cat", thread)
        AimogePages.show(first); AimogePages.show(second); AimogePages.close(first)
        assertEquals<AimogePage?>(second, AimogePages.open.value)
        AimogePages.close(second)
        assertNull(AimogePages.open.value)
    }
}
