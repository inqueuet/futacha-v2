package com.valoser.futacha.shared.ui.board

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.valoser.futacha.shared.ui.WithTestLastingWork
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/** ふたちゃ's NG sheet covers its screen: the answer to an entry is shown in it, and an entry not stored stays typed. */
@RunWith(RobolectricTestRunner::class)
class SheetNoticeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anEntryThatIsNotStoredStaysTypedAndItsAnswerIsSeen() {
        var words by mutableStateOf(listOf("前からの語"))
        var refuses = true
        val asked = mutableListOf<String>()
        val notices = SnackbarHostState()
        compose.setContent { WithTestLastingWork {
            val scope = rememberCoroutineScope()
            NgManagementSheet(
                onDismiss = {}, ngHeaders = emptyList(), ngWords = words, ngFilteringEnabled = true,
                onAddHeader = {}, onRemoveHeader = {}, onRemoveWord = {}, onToggleFiltering = {}, includeHeaderSection = false, notices = notices,
                onAddWord = { word ->
                    asked += word
                    if (!refuses) words = words + word
                    val answer = if (refuses) "保存できませんでした" else "NGワードを追加しました"
                    val _ = scope.launch { notices.showSnackbar(answer) }
                },
            )
        } }
        compose.onNodeWithTag("ng-management-input").performTextInput("新しい語")
        compose.onNodeWithContentDescription("追加").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("sheet-notice").assertIsDisplayed().assertTextContains("保存できませんでした")
        compose.onNodeWithTag("ng-management-input").assertTextContains("新しい語")

        compose.runOnIdle { refuses = false; notices.currentSnackbarData?.dismiss() }
        compose.onNodeWithContentDescription("追加").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("sheet-notice").assertTextContains("NGワードを追加しました")
        compose.onNodeWithTag("ng-management-input").assertTextContains("")
        compose.onNodeWithText("新しい語").assertExists()
        assertEquals(listOf("新しい語", "新しい語"), asked)
    }
}
