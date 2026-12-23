package com.valoser.futacha

import com.valoser.futacha.shared.testing.letTimePass
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.toshiaki.*
import com.valoser.futacha.shared.util.createFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey

/** としあき(仮): with the keyboard up, the caret of a long comment stays above the bottom bar (it hid from line 18). */
class CompatPostCaretAboveBarInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val db = "caret-${System.nanoTime()}.db"
    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/851.htm"
    private val board = ClassicBoard(compatBoardKey(boardUrl), "C", boardUrl, boardUrl, 0)
    private val tab = ClassicTab(compatTabKey(threadUrl), threadUrl, threadUrl, board.key, "C", "851", "C",
        insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
    private lateinit var storage: AndroidCompatibilityStore

    @After fun cleanup() {
        runBlocking { storage.closeForTest() }
        rule.activity.deleteDatabase(db)
    }

    @Test fun theCaretOfALongCommentStaysAboveTheBar() {
        rule.runOnUiThread { rule.activity.enableEdgeToEdge() }
        storage = AndroidCompatibilityStore(rule.activity, databaseName = db)
        runBlocking { storage.initialize(); storage.upsertBoard(board); storage.openTab(tab) }
        val fs = createFileSystem(rule.activity)
        rule.setContent { ToshiakiProfileTheme("mono") {
            ToshiakiPostScreen(tab, board, FakeBoardRepository(), store = storage, preferences = emptyMap(), appVersion = "test",
                fileSystem = fs, onToolbarEdit = {}, onPostSent = {}, onOpenHelp = {}, onBack = {})
        } }
        val field = rule.onNodeWithTag("compat-post-comment-field")
        field.performClick()
        rule.awaitRisenKeyboard()
        for (i in 1..30) {
            field.performKeyInput { pressKey(Key.Enter) }
            field.performTextInput("line$i")
            rule.letTimePass(300)
            val node = field.fetchSemanticsNode()
            val layout = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
            val l = layout.single()
            val caretBottom = node.positionInRoot.y + l.getLineBottom(l.lineCount - 1)
            val barTop = rule.onNodeWithTag("compat-post-bottom-bar").fetchSemanticsNode().boundsInRoot.top
            assertTrue("line ${i + 1}: caret $caretBottom under bar $barTop", caretBottom <= barTop)
            // The bar is the one lifted over the keyboard, on every line: without a keyboard it stands at the screen's foot.
            val keyboardTop = checkNotNull(keyboardTopOnScreen()) { "line ${i + 1}: the keyboard went away" }
            val barBottom = rule.onNodeWithTag("compat-post-bottom-bar").fetchSemanticsNode().let { it.positionOnScreen.y + it.size.height }
            assertTrue("line ${i + 1}: bar bottom $barBottom under the keyboard's top $keyboardTop", barBottom <= keyboardTop + 1f)
        }
    }
}
