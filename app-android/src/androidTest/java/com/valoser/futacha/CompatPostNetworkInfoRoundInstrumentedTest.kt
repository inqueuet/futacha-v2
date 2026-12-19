@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.classicToolbarMaster
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostScreen
import com.valoser.futacha.shared.ui.toshiaki.toshiakiToolbarLabel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The real posting screen: a network info that answers after the form was started over (a reset, or the send pressed)
 * writes nothing into it. Before, the slow answer added the host name and address to the cleared form, or to the text
 * the person was confirming for sending. The control: with nothing in between, the answer is added.
 */
class CompatPostNetworkInfoRoundInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val databaseName = "network_info_round_${System.nanoTime()}.db"
    private lateinit var store: AndroidCompatibilityStore
    private lateinit var loader: ImageLoader
    private lateinit var client: FakeHttp
    private val requestStarted = CompletableDeferred<Unit>()
    private val responseReady = CompletableDeferred<Unit>()
    private val responseSent = CompletableDeferred<Unit>()
    private val onBar = setOf("network_info", "reset", "send")

    @Before fun prepare() {
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        runBlocking {
            store.initialize()
            store.saveToolbar(ClassicToolbarSurface.POST, classicToolbarMaster(ClassicToolbarSurface.POST).mapIndexed { index, item ->
                ClassicToolbarItem(item.key, index, item.key in onBar)
            })
        }
        loader = ImageLoader.Builder(context).build()
        client = FakeHttp(HttpStack.OkHttp) {
            check(it.host == "ipinfo.io")
            requestStarted.complete(Unit)
            responseReady.await()
            responseSent.complete(Unit)
            respond("example.test", headers = mapOf("Content-Type" to "text/plain"))
        }
    }

    @After fun cleanup() {
        responseReady.complete(Unit)
        if (::client.isInitialized) client.close()
        if (::loader.isInitialized) loader.shutdown()
        if (::store.isInitialized) runBlocking { store.closeForTest() }
        context.deleteDatabase(databaseName)
    }

    private fun showTypeAndAsk() {
        val boardUrl = "https://img.2chan.net/b/"
        val board = ClassicBoard("round-board", "round", boardUrl, boardUrl, 0)
        val url = "${boardUrl}res/123.htm"
        val tab = ClassicTab("round-tab", url, url, board.key, board.name, "123", "round", insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
        runBlocking {
            store.upsertBoard(board)
            store.openTab(tab)
        }
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiPostScreen(
                        tab = tab, board = board, repository = null, httpClient = client.http,
                        store = store, preferences = emptyMap(), appVersion = "10.5",
                        fileSystem = null, onToolbarEdit = {}, onBack = {}
                    )
                }
            }
        }
        rule.onNodeWithTag("compat-post-comment-field").performClick()
        instrumentation.sendStringSync("typed")
        rule.waitForIdle()
        assertEquals("typed", currentText())
        rule.onNodeWithContentDescription(label("network_info")).performClick()
        rule.waitUntil(5_000) { requestStarted.isCompleted }
    }

    private fun label(key: String) = toshiakiToolbarLabel(ClassicToolbarSurface.POST, key)

    private fun answerAndSettle() {
        responseReady.complete(Unit)
        rule.waitUntil(5_000) { responseSent.isCompleted }
        // The answer still has to be read and handled on the screen's thread.
        Thread.sleep(500)
        rule.waitForIdle()
    }

    private fun currentText(): String = rule.onNodeWithTag("compat-post-comment-field")
        .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test fun withNothingInBetweenTheAnswerIsAdded() {
        showTypeAndAsk()
        answerAndSettle()
        rule.waitUntil(5_000) { currentText().contains("example.test") }
        assertTrue(currentText().startsWith("typed"))
    }

    @Test fun anAnswerAfterAResetWritesNothing() {
        showTypeAndAsk()
        rule.onNodeWithContentDescription(label("reset")).performClick()
        rule.waitForIdle()
        assertEquals("", currentText())
        answerAndSettle()
        assertEquals("", currentText())
    }

    @Test fun anAnswerWhileTheSendIsBeingConfirmedWritesNothing() {
        showTypeAndAsk()
        rule.onNodeWithContentDescription(label("send")).performClick()
        rule.onNodeWithText("投稿の確認").fetchSemanticsNode()
        answerAndSettle()
        assertEquals("typed", currentText())
    }
}
