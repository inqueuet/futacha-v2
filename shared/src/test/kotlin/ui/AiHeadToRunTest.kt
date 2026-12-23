package com.valoser.futacha.shared.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/** A command waiting for the app is judged once: grown old in its wait it stays given out until it is taken off. */
@RunWith(RobolectricTestRunner::class)
class AiHeadToRunTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aCommandGivenOutStaysGivenOutAndTheNextIsJudgedAnew() {
        var head by mutableStateOf<String?>("first")
        var recomposed by mutableIntStateOf(0)
        var decision = AiCommandHoldDecision.Run
        val given = mutableListOf<String?>()
        compose.setContent { WithTestLastingWork {
            recomposed.toString()
            given += rememberAiHeadToRun(head) { decision }
        } }
        compose.waitForIdle()
        decision = AiCommandHoldDecision.DropExpired
        recomposed++
        compose.waitForIdle()
        assertEquals(listOf<String?>("first", "first"), given.toList())
        head = "second"
        compose.waitForIdle()
        assertEquals(null, given.last())
        decision = AiCommandHoldDecision.Run
        head = "third"
        compose.waitForIdle()
        assertEquals("third", given.last())
    }
}
