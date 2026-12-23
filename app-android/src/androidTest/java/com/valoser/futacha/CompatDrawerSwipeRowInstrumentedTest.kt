package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiDismissibleDrawerRow
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiRowRemoval
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** A16 (owner 2026-12-09): としあき's swipe-to-remove drawer row follows its content's height, not its first one. */
class CompatDrawerSwipeRowInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun aRowWhoseContentGrowsKeepsItsWholeHeightAndStillCollapses() {
        val height = mutableStateOf(40)
        var dismissed = 0
        rule.setContent {
            Column {
                Box(Modifier.testTag("row")) {
                    ToshiakiDismissibleDrawerRow(itemKey = "a", onDismissed = ToshiakiRowRemoval { dismissed++; kotlinx.coroutines.CompletableDeferred(true) }) {
                        Box(Modifier.fillMaxWidth().height(height.value.dp))
                    }
                }
            }
        }
        rule.onNodeWithTag("row").assertHeightIsEqualTo(40.dp)
        rule.runOnUiThread { height.value = 80 }
        rule.waitForIdle()
        rule.onNodeWithTag("row").assertHeightIsEqualTo(80.dp)
        rule.onNodeWithTag("row").performTouchInput { swipeRight(durationMillis = 200) }
        rule.waitUntil(5_000) { dismissed == 1 }
        assertEquals(1, dismissed)
    }
}
