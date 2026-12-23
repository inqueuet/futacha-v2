package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.valoser.futacha.shared.network.aimoge.AimogeDelChoice
import com.valoser.futacha.shared.network.aimoge.AimogePrompts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A report typed for one del-or-report question never carries to the next one. Two questions in a row replace each
 * other within one frame (the first's answer resumes its asker at once, which asks again), so the dialog is drawn in
 * the same place; before, its reason, text and report mode stayed, and a tap meant for the new question sent the old
 * report about another post.
 */
@RunWith(RobolectricTestRunner::class)
class AimogeQuestionDialogsTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @AfterTest fun end() { scope.cancel(); AimogePrompts.detachHost() }

    @Test fun aReportTypedForOneQuestionIsNotThereForTheNext() {
        AimogePrompts.attachHost()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme {
                val del by AimogePrompts.delChoice.collectAsState()
                val choice by AimogePrompts.choice.collectAsState()
                AimogeQuestionDialogs(del, choice)
            }
        }}
        val answers = mutableListOf<AimogeDelChoice?>()
        scope.launch {
            answers += AimogePrompts.askDelOrReport()
            // The second question is published in the same call that answered the first.
            answers += AimogePrompts.askDelOrReport()
        }
        compose.onNodeWithTag("aimoge-report").performClick()
        compose.onNodeWithTag("aimoge-report-detail").performTextInput("前のレスの話")
        // The first question ends without the dialog (the app locked, say) and the next one comes in the same frame.
        compose.runOnIdle { AimogePrompts.delChoice.value!!.complete(null) }
        compose.waitForIdle()
        // The new question starts at its own beginning: not in report mode, no text.
        compose.onNodeWithTag("aimoge-report-detail").assertDoesNotExist()
        compose.onNodeWithTag("aimoge-del").performClick()
        compose.waitForIdle()
        assertEquals(listOf<AimogeDelChoice?>(null, AimogeDelChoice.Del), answers)
    }
}
