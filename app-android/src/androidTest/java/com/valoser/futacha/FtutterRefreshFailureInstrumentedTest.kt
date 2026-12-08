@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import coil3.ImageLoader
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.repo.*
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.ftutter.*
import com.valoser.futacha.shared.ui.image.*
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.*
import org.junit.Assert.*

/**
 * 更新の失敗（2026-11-08に原作で確かめた）：原作は本文と題名を消して「！」だけを出し、更新し直すと戻る。
 * 通信は手元の模擬だけ。
 */
class FtutterRefreshFailureInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val board = BoardSummary("fail", "Fail board", "test", "https://may.2chan.net/b/", "")
    private val page = ThreadPage("100", null, null, null, listOf(post("100"), post("101")))
    private val entry = ThreadHistoryEntry("100", board.id, "Failure thread", "", board.name, board.url, 1, 2)
    @Volatile private var failure: Throwable? = null
    @Volatile private var fetches = 0
    @Volatile private var archive: ThreadPage? = null
    @Volatile private var archiveAsks = 0
    private val notices = CopyOnWriteArrayList<String>()
    private val repo = object : BoardRepository by FakeBoardRepository() {
        override suspend fun getThreadContent(board: String, threadId: String): ThreadPageContent {
            fetches++; failure?.let { throw it }; return ThreadPageContent(page)
        }
        override suspend fun getThreadContentByUrl(threadUrl: String): ThreadPageContent {
            archiveAsks++
            return archive?.let { ThreadPageContent(it) } ?: throw NetworkException("no archive", statusCode = 404)
        }
    }
    private lateinit var loader: ImageLoader
    private val client = FakeHttp(HttpStack.OkHttp) { respond("") }
    private fun post(id: String) = Post(id, author = null, subject = null, timestamp = "", messageHtml = "fail-body-$id", imageUrl = null, thumbnailUrl = null)
    @Before fun prepare() { loader = ImageLoader.Builder(rule.activity).build() }
    @After fun cleanup() {
        rule.runOnUiThread { rule.activity.setContent {} }; rule.waitForIdle()
        loader.shutdown(); client.close()
    }
    private fun start(preferences: Map<String, String>) {
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                FtutterTheme(null, FtutterBrightness.LIGHT) {
                    FtutterThreadScreen(board, FtutterThreadRef(board.id, "100", entry.title), repo, client?.http,
                        preferences, parseFtutterDesign(preferences), entry, emptySet(), null,
                        { _, _ -> }, {}, {}, {}, { _, _, _, _ -> }, {}, {}, {}, { notices += it })
                }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithText("fail-body-100").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun refreshAndWait(count: Int) {
        rule.onNodeWithTag("ftutter-thread-tool-refresh").performClick()
        rule.waitUntil(10_000) { fetches >= count }
        rule.waitForIdle()
    }
    @Test fun aFailedRefreshShowsOnlyTheMarkAndARetryBringsThePostsBack() {
        start(emptyMap())
        val before = fetches
        failure = NetworkException("offline fixture", statusCode = null)
        refreshAndWait(before + 1)
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("ftutter-thread-failed").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ftutter-thread-title-failed").assertIsDisplayed()
        rule.onAllNodesWithText("fail-body-100").assertCountEquals(0)
        rule.onAllNodesWithText("Failure thread").assertCountEquals(0)
        assertTrue("原作は知らせを出さない: $notices", notices.isEmpty())
        failure = null
        refreshAndWait(before + 2)
        rule.waitUntil(5_000) { rule.onAllNodesWithText("fail-body-100").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag("ftutter-thread-failed").assertCountEquals(0)
        rule.onAllNodesWithTag("ftutter-thread-title-failed").assertCountEquals(0)
    }
    @Test fun aFallenThreadStillKeepsItsPosts() {
        start(emptyMap())
        val before = fetches
        failure = NetworkException("gone fixture", statusCode = 404)
        refreshAndWait(before + 1)
        rule.waitUntil(5_000) { notices.contains("スレッドは落ちています") }
        rule.onNodeWithText("fail-body-100").assertExists()
        rule.onAllNodesWithTag("ftutter-thread-failed").assertCountEquals(0)
    }
    @Test fun aThreadThatNeverLoadedAlsoShowsOnlyTheMark() {
        failure = NetworkException("offline fixture", statusCode = null)
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                FtutterTheme(null, FtutterBrightness.LIGHT) {
                    FtutterThreadScreen(board, FtutterThreadRef(board.id, "100", entry.title), repo, client?.http,
                        emptyMap(), parseFtutterDesign(emptyMap()), entry, emptySet(), null,
                        { _, _ -> }, {}, {}, {}, { _, _, _, _ -> }, {}, {}, {}, { notices += it })
                }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("ftutter-thread-failed").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ftutter-thread-title-failed").assertIsDisplayed()
        rule.onAllNodesWithTag("ftutter-thread-error").assertCountEquals(0)
        assertTrue(notices.isEmpty())
    }
    private fun openNeverLoaded(preferences: Map<String, String>) {
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                FtutterTheme(null, FtutterBrightness.LIGHT) {
                    FtutterThreadScreen(board, FtutterThreadRef(board.id, "100", entry.title), repo, client?.http,
                        preferences, parseFtutterDesign(preferences), entry, emptySet(), null,
                        { _, _ -> }, {}, {}, {}, { _, _, _, _ -> }, {}, {}, {}, { notices += it })
                }
            }
        }
    }
    /** M23（2026-11-08に原作で確かめた）：1度も読めていない落ちたスレは「ここまで読んだ」と落ちた帯だけ、ボタンも知らせも無い。 */
    @Test fun aFallenThreadThatNeverLoadedShowsOnlyTheBandsLikeTheOriginal() {
        failure = NetworkException("gone fixture", statusCode = 404)
        openNeverLoaded(emptyMap())
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("ftutter-thread-fallen").fetchSemanticsNodes().isNotEmpty() }
        // The quiet archive look-up runs first; once it misses, the band says so (exact text), as 05e02d5.
        rule.waitUntil(15_000) { archiveAsks >= 1 }
        val band = hasText("スレッドは落ちています（過去ログは見つかりませんでした）") and hasAnyAncestor(hasTestTag("ftutter-end-band"))
        rule.waitUntil(10_000) { rule.onAllNodes(band).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(band).assertIsDisplayed()
        rule.onNodeWithTag("ftutter-kokomade").assertIsDisplayed()
        rule.onAllNodesWithTag("ftutter-thread-error").assertCountEquals(0)
        rule.onAllNodesWithTag("ftutter-archive").assertCountEquals(0)
        rule.onAllNodesWithText("再読み込み").assertCountEquals(0)
        rule.waitForIdle()
        assertTrue("原作は知らせを出さない: $notices", notices.isEmpty())
    }
    /** User request 2026-11-12: like the other modes, a fallen thread fetches its archive by itself (the original needs the button). */
    @Test fun aFallenThreadFetchesItsArchiveWithoutTheButton() {
        failure = NetworkException("gone fixture", statusCode = 404)
        archive = ThreadPage("100", null, null, null, listOf(post("100").copy(messageHtml = "archived-body-100")))
        openNeverLoaded(emptyMap())
        rule.waitUntil(15_000) { rule.onAllNodesWithText("archived-body-100").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(archiveAsks >= 1)
        assertTrue("見つかった時は知らせない: $notices", notices.none { "見つかりません" in it })
    }
    @Test fun anAutomaticArchiveLookupThatFindsNothingStaysQuiet() {
        failure = NetworkException("gone fixture", statusCode = 404)
        openNeverLoaded(emptyMap())
        rule.waitUntil(15_000) { archiveAsks >= 1 }
        repeat(3) { rule.waitForIdle(); Thread.sleep(300) }
        assertTrue("自動の時は知らせない: $notices", notices.isEmpty())
    }
}
