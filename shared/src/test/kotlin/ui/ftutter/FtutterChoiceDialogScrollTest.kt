package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * audit2 S14B-01: ふたったー風's gesture assignment dialog lists 21 actions without scrolling; the last ones were cut
 * off and could not be chosen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h640dp")
class FtutterChoiceDialogScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theLastOfManyChoicesCanBeScrolledToAndChosen() {
        val choices = FtutterGestureAction.entries.map { it.name }
        var chosen = -1
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            FtutterChoiceDialog("ジェスチャー", choices, onDismiss = {}) { chosen = it }
        }}
        compose.waitForIdle()

        compose.onNodeWithTag("ftutter-choice-${choices.lastIndex}").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(choices.lastIndex, chosen)
    }
}
