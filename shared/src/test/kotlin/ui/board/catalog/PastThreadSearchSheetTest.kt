package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.network.ArchiveSearchAnswer
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.ArchiveSearchScope
import kotlinx.coroutines.CancellationException
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * futacha's past-log sheet. A retry repeats the search it shows: after "他の保存先も検索" failed, 再試行 asks every place
 * again (before, it ran the usual search of the screen). A timeout inside that search ends the spinner with a message
 * (before, every cancellation was thrown on, and the sheet stayed at 検索中…). An あいもげ board shows no such button.
 */
@RunWith(RobolectricTestRunner::class)
class PastThreadSearchSheetTest {
    @get:Rule val compose = createComposeRule()

    private val item = ArchiveSearchItem("1440038751", "may", "b", title = "見つけたスレ", htmlUrl = "https://may.2chan.net/b/res/1440038751.htm")

    private val loader by lazy { com.valoser.futacha.shared.ui.screenshot.ScreenFixtures.imageLoader() }

    private fun show(searchAll: (suspend () -> ArchiveSearchAnswer)?, onRetry: () -> Unit = {}) = compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
        androidx.compose.runtime.CompositionLocalProvider(
            com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader provides loader,
        ) { PastThreadSearchResultSheet(
            state = ArchiveSearchState.Success(emptyList(), null),
            onDismiss = {},
            onRetry = onRetry,
            onItemSelected = {},
            query = "SKYRIM",
            archiveScope = ArchiveSearchScope("may", "b"),
            searchAllSources = searchAll,
        ) }
    }}

    @Test fun aRetryAfterTheSearchOfEveryPlaceAsksEveryPlaceAgain() {
        val answers = ArrayDeque(listOf(
            ArchiveSearchAnswer.Unknown(listOf("ふたポ：検索結果を取得できませんでした")),
            ArchiveSearchAnswer.Found(listOf(item), listOf("ふたばフォレスト：検索がタイムアウトしました")),
        ))
        var asked = 0
        var usualRetries = 0
        show(searchAll = { asked++; answers.removeFirst() }, onRetry = { usualRetries++ })
        compose.onNodeWithText("他の保存先も検索").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("見つかりませんでしたが", substring = true).assertExists()
        compose.onNodeWithText("再試行").performClick()
        compose.waitForIdle()
        assertEquals(2, asked)
        assertEquals(0, usualRetries)
        compose.onNodeWithText("見つけたスレ", substring = true).assertExists()
        compose.onNodeWithText("問い合わせできなかった保存先があります", substring = true).assertExists()
    }

    @Test fun aTimeoutInsideEndsTheSpinner() {
        show(searchAll = { ArchiveSearchAnswer.Failed(CancellationException("inside")) })
        compose.onNodeWithText("他の保存先も検索").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("過去ログ検索がタイムアウトしました").assertExists()
        assertEquals(0, compose.onAllNodesWithText("検索中…").fetchSemanticsNodes().size)
    }

    @Test fun noSearchOfEveryPlaceShowsNoButton() {
        show(searchAll = null)
        compose.onNodeWithText("過去スレ検索結果").assertExists()
        assertEquals(0, compose.onAllNodesWithText("他の保存先も検索").fetchSemanticsNodes().size)
    }
}
