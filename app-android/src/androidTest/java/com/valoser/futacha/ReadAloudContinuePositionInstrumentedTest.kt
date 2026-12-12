@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import coil3.ImageLoader
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.board.LocalThreadSearchJumpState
import com.valoser.futacha.shared.ui.board.ScreenPreferencesState
import com.valoser.futacha.shared.ui.board.thread.THREAD_SEARCH_JUMP_UNAVAILABLE
import com.valoser.futacha.shared.ui.board.thread.ThreadScreen
import com.valoser.futacha.shared.ui.board.thread.ThreadSearchJumpState
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 12-8 (plan chapter 3, 7 A): the ふたちゃ mode's thread opened from the continue-reading shortcut goes on to the post
 * being read, past the history's saved position; a post that is not there leaves the saved position without a message.
 * (FutachaApp hands the shortcut's post to the thread as this request; the frozen modes are not given one.)
 */
class ReadAloudContinuePositionInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var loader: ImageLoader? = null
    private val board = BoardSummary("img-b", "img", "", "https://img.2chan.net/b/", "")
    private val threadUrl = "https://img.2chan.net/b/res/123.htm"
    private val targetBody = "読み上げの続きのレス"

    @After fun cleanup() {
        rule.runOnUiThread { rule.activity.setContent {} }
        rule.waitForIdle()
        loader?.shutdown()
    }

    private fun open(continuePostId: String) {
        val imageLoader = ImageLoader(rule.activity).also { loader = it }
        val savedPosition = ThreadHistoryEntry("123", board.id, "続きスレ", "", board.name, board.url, 1L, 80, lastReadItemIndex = 2)
        val page = ThreadPage("123", "続きスレ", null, null, List(80) { index ->
            Post(
                (123 + index).toString(), index, null, null, "",
                messageHtml = if (index == 60) targetBody else "通常のレス $index",
                imageUrl = null, thumbnailUrl = null
            )
        })
        val repository = object : BoardRepository by FakeBoardRepository() {
            override suspend fun getThread(board: String, threadId: String) = page
            override suspend fun getThreadByUrl(threadUrl: String) = page
            override suspend fun getThreadContent(board: String, threadId: String) = ThreadPageContent(page)
            override suspend fun getThreadContentByUrl(threadUrl: String) = ThreadPageContent(page)
        }
        val jumps = ThreadSearchJumpState().apply { select(threadUrl, continuePostId, continueReadAloud = true) }
        rule.setContent { MaterialTheme {
            CompositionLocalProvider(
                LocalThreadSearchJumpState provides jumps,
                LocalFutachaImageLoader provides imageLoader,
                LocalFutachaCatalogImageLoader provides imageLoader
            ) {
                ThreadScreen(
                    board = board, history = listOf(savedPosition), threadId = "123",
                    threadTitle = "続きスレ", initialReplyCount = 80, repository = repository,
                    preferencesState = ScreenPreferencesState("test"), onBack = {}
                )
            }
        } }
    }

    private fun shown(text: String) =
        rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
            rule.onNodeWithText(text, substring = true, useUnmergedTree = true).isDisplayed()

    @Test fun theThreadOpensAtThePostBeingRead() {
        open(continuePostId = "183")
        rule.waitUntil(15_000) { shown(targetBody) }
        rule.onNodeWithText(targetBody, substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aPostThatIsNotThereLeavesTheSavedPositionWithoutAMessage() {
        open(continuePostId = "999999")
        rule.waitUntil(15_000) { shown("通常のレス 2") }
        Thread.sleep(1_500)
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText(THREAD_SEARCH_JUMP_UNAVAILABLE).fetchSemanticsNodes().isEmpty())
        assertTrue(!shown(targetBody))
    }
}
