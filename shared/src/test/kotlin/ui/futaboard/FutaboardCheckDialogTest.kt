package com.valoser.futacha.shared.ui.futaboard

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.util.createFileSystem
import com.valoser.futacha.shared.network.aimoge.AimogePromptRequest
import com.valoser.futacha.shared.network.aimoge.AimogePrompts
import com.valoser.futacha.shared.network.futaboard.FUTABOARD_CHECK_PAGE_URL
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.aimoge.AimogeWritePromptHost
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ふたボード's check of the person is asked over every mode, whether あいもげ is on or not, and only an answer sends anything. */
@RunWith(RobolectricTestRunner::class)
class FutaboardCheckDialogTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val unlocked = mutableStateOf(true)

    @AfterTest fun end() { scope.cancel(); AimogePrompts.answerOpenQuestionsNo() }

    private fun host() {
        AimogeAvailability.sitesEnabled = false
        val store = androidCompatibilityStore(createFileSystem(ApplicationProvider.getApplicationContext<Context>()))
        compose.setContent { WithTestLastingWork { MaterialTheme {
            CompositionLocalProvider(LocalFutachaAppUnlocked provides unlocked.value) { AimogeWritePromptHost(store) }
        } } }
        compose.waitForIdle()
    }

    private fun ask(page: String = FUTABOARD_CHECK_PAGE_URL) = scope.async { AimogePrompts.ask(AimogePromptRequest.FutaboardCheck(page)) }
        .also { compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("futaboard-check-done")).fetchSemanticsNodes().isNotEmpty() } }

    @Test fun theAnswerIsWhatThePersonPressed() {
        host()
        for ((tag, wanted) in listOf("futaboard-check-done" to true, "futaboard-check-cancel" to false)) {
            val answer = ask()
            compose.onNodeWithText("認証が終わった").assertExists()
            compose.onNodeWithTag(tag).performClick()
            compose.waitUntil(10_000) { answer.isCompleted }
            assertEquals(wanted, runBlocking { answer.await() }, tag)
            compose.waitForIdle()
            compose.onAllNodesWithTag("futaboard-check-page").assertCountEquals(0)
        }
    }

    @Test fun aPostsDelPageSaysWhatToPressThere() {
        host()
        val answer = ask("https://board.futakuro.com/may/abuse.php?postNo=7")
        compose.onNodeWithText("delを送った").performClick()
        compose.waitUntil(10_000) { answer.isCompleted }
        assertTrue(runBlocking { answer.await() })
    }

    @Test fun theLockAnswersNo() {
        host()
        val answer = ask()
        unlocked.value = false
        compose.waitForIdle()
        compose.waitUntil(10_000) { answer.isCompleted }
        assertFalse(runBlocking { answer.await() })
    }

    @Test fun theWindowGoesToFutaboardOnly() {
        for (page in listOf(FUTABOARD_CHECK_PAGE_URL, "https://board.futakuro.com/may/res/1.htm")) assertTrue(isFutaboardCheckPage(page), page)
        for (page in listOf(null, "", "http://board.futakuro.com/captcha_gate.php", "https://evilboard.futakuro.com.example/", "https://board.futakuro.com@evil.example/",
            "https://board.futakuro.com:8443/", "https://kako.futakuro.com/", "javascript:alert(1)", "intent://board.futakuro.com/#Intent;end")) assertFalse(isFutaboardCheckPage(page), page.orEmpty())
    }
}
