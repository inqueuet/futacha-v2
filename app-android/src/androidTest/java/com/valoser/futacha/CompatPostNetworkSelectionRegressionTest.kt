@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package com.valoser.futacha

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.classicToolbarMaster
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostScreen
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Real production screen. Only network response timing and the isolated DB are controlled. */
class CompatPostNetworkSelectionRegressionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val databaseName = "selection_network_diagnostic_${System.nanoTime()}.db"
    private lateinit var store: AndroidCompatibilityStore
    private lateinit var loader: ImageLoader
    private lateinit var client: FakeHttp
    private val requestStarted = CompletableDeferred<Unit>()
    private val responseReady = CompletableDeferred<Unit>()
    private val body = "prefix " + "alpha beta ".repeat(8) + "gamma"

    @Before fun prepare() {
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        runBlocking {
            store.initialize()
            store.saveToolbar(ClassicToolbarSurface.POST, classicToolbarMaster(ClassicToolbarSurface.POST).mapIndexed { index, item ->
                ClassicToolbarItem(item.key, index, item.key == "network_info")
            })
        }
        loader = ImageLoader.Builder(context).build()
        client = FakeHttp(HttpStack.OkHttp) {
            check(it.host == "ipinfo.io")
            requestStarted.complete(Unit)
            responseReady.await()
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

    private fun showAndRequestNetworkInfo() {
        val boardUrl = "https://img.2chan.net/b/"
        val board = ClassicBoard("diagnostic-board", "diagnostic", boardUrl, boardUrl, 0)
        val url = "${boardUrl}res/123.htm"
        val tab = ClassicTab("diagnostic-tab", url, url, board.key, board.name, "123", "diagnostic", insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
        runBlocking {
            store.upsertBoard(board)
            store.openTab(tab)
        }
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiPostScreen(
                        tab = tab, board = board, repository = null, httpClient = client?.http,
                        store = store, preferences = emptyMap(), appVersion = "10.5",
                        fileSystem = null, onToolbarEdit = {}, onBack = {}
                    )
                }
            }
        }
        val field = rule.onNodeWithTag("compat-post-comment-field")
        field.performClick()
        instrumentation.sendStringSync("prefix ")
        rule.waitForIdle()
        assertEquals("prefix ", currentText())
        rule.onNodeWithContentDescription("回線情報").performClick()
        rule.waitUntil(5_000) { requestStarted.isCompleted }
        field.performClick()
        // Restore cursor to the end of the text with a real keyboard key (Ctrl+End: the
        // TextFieldState field's plain End stops before a line's trailing space), then type normally.
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) {
            instrumentation.sendKeySync(android.view.KeyEvent(now, now, action,
                android.view.KeyEvent.KEYCODE_MOVE_END, 0, android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_CTRL_LEFT_ON))
        }
        instrumentation.sendStringSync("alpha beta ".repeat(8) + "gamma")
        rule.waitForIdle()
        assertEquals(body, currentText())
    }

    private fun currentText(): String = rule.onNodeWithTag("compat-post-comment-field")
        .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test fun networkReplyPreservesNewKeyboardInput() {
        showAndRequestNetworkInfo()
        responseReady.complete(Unit)
        rule.waitUntil(5_000) { currentText().contains("example.test") }
        assertTrue(currentText().startsWith(body))
    }

    @Test fun networkReplyDuringLongPressOfNewKeyboardInput() {
        showAndRequestNetworkInfo()
        val node = rule.onNodeWithTag("compat-post-comment-field")
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val point = layouts.single().getBoundingBox(body.length - 2).center
        // A labeled Material3 TextField positions its editable text below the label.
        val xInset = with(rule.density) { 16.dp.toPx() }
        val yInset = with(rule.density) { 24.dp.toPx() }
        node.performTouchInput {
            down(point + Offset(xInset, yInset))
            advanceEventTime(800)
            move()
        }
        rule.waitForIdle()
        val selection = node.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertFalse(selection.collapsed)
        assertEquals("gamma", body.substring(selection.min, selection.max))
        responseReady.complete(Unit)
        rule.waitUntil(5_000) { currentText().contains("example.test") }
        assertTrue(currentText().startsWith(body))
        node.performTouchInput { up() }
        rule.waitForIdle()
    }
}
