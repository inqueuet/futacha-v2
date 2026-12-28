package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.ui.WithTestLastingWork
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** ふたばー風's long-press sheet shows the post it is for, and a long post leaves the sheet's items on the screen. */
@RunWith(RobolectricTestRunner::class)
class FutaberSheetPreviewTest {
    @get:Rule val compose = createComposeRule()

    private fun show(preview: String) = compose.setContent { WithTestLastingWork {
        FutaberActionSheet("レス:3", listOf(FutaberPostAction("quote", "引用") {}), onDismiss = {}, preview = preview)
    } }

    @Test fun thePostIsShownUnderTheHeading() {
        show("一行目\n二行目")
        compose.onNodeWithText("レス:3").assertIsDisplayed()
        compose.onNodeWithTag("futaber-sheet-preview").assertIsDisplayed().assertTextEquals("一行目\n二行目")
    }

    @Test fun aSheetWithoutAPostHasNoEmptyLine() {
        show("")
        compose.onNodeWithTag("futaber-sheet-preview").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w320dp-h480dp") fun aLongPostLeavesTheItemsOnASmallScreen() {
        show((1..200).joinToString("\n") { "とても長い本文の $it 行目です" })
        compose.onNodeWithText("引用").assertIsDisplayed()
        compose.onNodeWithTag("futaber-action-cancel").assertIsDisplayed()
    }
}
