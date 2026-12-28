package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.ui.WithTestLastingWork
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The notice about NG expressions that stopped: without the words, once each until the app ends, and it can be switched off. */
@RunWith(RobolectricTestRunner::class)
class FtutterSlowNgNoticeTest {
    @get:Rule val compose = createComposeRule()

    private fun rule(word: String) = FtutterNgRule(word, FtutterNgType.WORD.stored, isReg = true)

    @Test fun theNoticeDoesNotShowTheWord() {
        val notice = ftutterSlowNgNotice(listOf(rule("見たくない語.+"), rule("もう一つ.+")))!!
        assertFalse("見たくない" in notice || "もう一つ" in notice, notice)
        assertEquals(true, "2件" in notice)
        assertEquals(null, ftutterSlowNgNotice(emptyList()))
    }

    @Test fun aScreenOpenedAgainDoesNotTellOfTheSameRuleAgain() {
        val told = mutableListOf<String>()
        var screen by mutableStateOf(0)
        var rules by mutableStateOf(listOf(rule("再び一.+")))
        compose.setContent { WithTestLastingWork { androidx.compose.runtime.key(screen) { FtutterSlowNgNoticeEffect(rules, enabled = true) { told += it } } } }
        compose.waitForIdle()
        assertEquals(1, told.size)
        screen = 1
        compose.waitForIdle()
        assertEquals(1, told.size, "opened again")
        rules = listOf(rule("再び一.+"), rule("再び二.+"))
        compose.waitForIdle()
        assertEquals(listOf(true, true), told.map { "1件" in it }, "only the new one is told of")
    }

    @Test fun switchedOffNothingIsToldAndTheRuleIsNotTakenForTold() {
        val told = mutableListOf<String>()
        var enabled by mutableStateOf(false)
        compose.setContent { WithTestLastingWork { FtutterSlowNgNoticeEffect(listOf(rule("消した.+")), enabled) { told += it } } }
        compose.waitForIdle()
        assertEquals(emptyList(), told)
        enabled = true
        compose.waitForIdle()
        assertEquals(1, told.size)
    }
}
