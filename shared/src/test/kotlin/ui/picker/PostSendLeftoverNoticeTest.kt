package com.valoser.futacha.shared.ui.picker

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The notice of a post the app ended during is a window of its own that stays until OK, and the mark goes only then:
 * a notice under the post sheet, or one that cleared itself, could go unseen and the kept text be sent again.
 */
@RunWith(RobolectricTestRunner::class)
class PostSendLeftoverNoticeTest {
    @get:Rule val compose = createComposeRule()
    private val key = PostSendKey("ftutter", "may-b", "123")
    private val root = Files.createTempDirectory("futacha-send-notice").toFile()
    /** Made inside each test (the store's SQL log names the test that made it). */
    private fun newStore() = androidCompatibilityStore(JvmFileSystem(root)).also { runBlocking { it.initialize() } }

    @AfterTest fun clean() {
        PostSendsInThisProcess.asInANewProcessForTest()
        root.deleteRecursively()
    }

    @Test fun theNoticeStaysUntilOkAndOnlyThenTheMarkGoes() {
        val store = newStore()
        runBlocking { store.saveSharedData(mapOf(key.storageKey to "1")) }
        val openState = mutableStateOfTrue()
        var open by openState
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { if (open) PostSendLeftoverNotice(store, key) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(POST_SEND_UNKNOWN_NOTICE).fetchSemanticsNodes().isNotEmpty() }
        // Closed unseen (the screen went): the mark stays, and the next opening tells it again.
        open = false
        compose.waitForIdle()
        assertEquals(PostSendLeftover.EndedMidSend, runBlocking { PostSendMarks(store).leftover(key) }, "an unseen notice keeps the mark")
        open = true
        compose.waitUntil(5_000) { compose.onAllNodesWithText(POST_SEND_UNKNOWN_NOTICE).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(POST_SEND_UNKNOWN_OK_TAG).performClick()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText(POST_SEND_UNKNOWN_NOTICE).fetchSemanticsNodes().size)
        compose.waitUntil(5_000) { runBlocking { PostSendMarks(store).leftover(key) } == PostSendLeftover.None }
        assertEquals(PostSendLeftover.None, runBlocking { PostSendMarks(store).leftover(key) }, "seen, the mark goes")
    }

    @Test fun noMarkNoNotice() {
        val store = newStore()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { PostSendLeftoverNotice(store, key) } }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText(POST_SEND_UNKNOWN_NOTICE).fetchSemanticsNodes().size)
    }

    /** Each leftover says what it is: an unknown result, a post that was taken. */
    @Test fun eachLeftoverIsToldInItsOwnWords() {
        val store = newStore()
        val other = PostSendKey("ftutter", "may-b", "456")
        runBlocking { store.saveSharedData(mapOf(key.storageKey to "unknown", other.storageKey to "accepted")) }
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { PostSendLeftoverNotice(store, key) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(POST_SEND_RESULT_UNKNOWN_NOTICE).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(PostSendLeftover.Accepted, runBlocking { PostSendMarks(store).leftover(other) })
    }

    /** A record that could not be read at the opening is read again while the form is open, and then told. */
    @Test fun aRecordThatCouldNotBeReadIsReadAgain() {
        val real = newStore()
        runBlocking { real.saveSharedData(mapOf(key.storageKey to "1")) }
        var failures = 2
        val flaky = object : com.valoser.futacha.shared.classic.ClassicStore by real {
            override suspend fun loadSharedData(): Map<String, String> =
                if (failures-- > 0) throw java.io.IOException("unreadable") else real.loadSharedData()
        }
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { PostSendLeftoverNotice(flaky, key) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(POST_SEND_UNKNOWN_NOTICE).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun mutableStateOfTrue() = androidx.compose.runtime.mutableStateOf(true)
}
