package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import com.valoser.futacha.shared.classic.CLASSIC_NG_REGEX_SLOW_PROBLEM
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.futaber.futaberStoppedNgCount
import com.valoser.futacha.shared.ui.ftutter.FtutterNgRule
import com.valoser.futacha.shared.ui.ftutter.FtutterNgType
import com.valoser.futacha.shared.ui.ftutter.encodeFtutterNgList
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/** An NG expression that is not used any more says so in としあき(仮)'s list, and ふたばー風 counts it. */
@RunWith(RobolectricTestRunner::class)
class ToshiakiStoppedNgRuleShownTest {
    @get:Rule val compose = createComposeRule()

    private fun rule(word: String, regex: Boolean) =
        ClassicNgRule(classicNgRuleId(ClassicNgKind.THREAD_IGNORE, "*", word), ClassicNgKind.THREAD_IGNORE, "*", word, 0, isRegex = regex)

    private val rules = listOf(rule("(s+){1,30}t", true), rule(".*広告.*", true), rule("(s+){1,30}t ", false))

    @Test fun onlyTheStoppedRuleSaysSo() {
        compose.setContent { WithTestLastingWork {
            ToshiakiNgRuleManagementDialog(notice = null, title = "NGワード", rules = rules, referenceKind = ClassicNgKind.THREAD_IGNORE,
                onDelete = {}, onDeleteAll = {}, onDismiss = {})
        } }
        val problems = compose.onAllNodesWithTag("compat-ng-rule-problem", useUnmergedTree = true)
        compose.waitUntil(20_000) { problems.fetchSemanticsNodes().isNotEmpty() }
        problems.assertCountEquals(1)[0].assertTextEquals(CLASSIC_NG_REGEX_SLOW_PROBLEM)
    }

    @Test fun futaberCountsTheStoppedOnesOfBothLists() {
        val shared = encodeFtutterNgList(listOf(
            FtutterNgRule("(u+){1,30}v", FtutterNgType.WORD.stored, isReg = true),
            FtutterNgRule("(u+){1,30}w", FtutterNgType.WORD.stored, isReg = true, isActive = false),
            FtutterNgRule("ふつう.*", FtutterNgType.WORD.stored, isReg = true),
        ))
        assertEquals(2, futaberStoppedNgCount(rules, shared))
        assertEquals(0, futaberStoppedNgCount(emptyList(), null))
    }
}
