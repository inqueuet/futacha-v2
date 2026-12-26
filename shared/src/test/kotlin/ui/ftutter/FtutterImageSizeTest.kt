package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The picture of a reply as it is laid out: in a column, beside the text, and in a parent that asks for the width first. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp")
class FtutterImageSizeTest {
    @get:Rule val compose = createComposeRule()

    private val wide = FtutterImageBox(maxWidth = null, maxHeight = 400f, aspect = 2f, grows = true)
    private val untouched = FtutterImageBox(maxWidth = null, maxHeight = 125f, aspect = 2f, grows = false)

    @Test fun aGrownPictureKeepsItsShapeAndLeavesRoomForTheText() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            Column(Modifier.width(300.dp)) {
                Box(Modifier.ftutterImageSize(wide, beside = false).testTag("above"))
                Row {
                    Box(Modifier.ftutterImageSize(wide, beside = true).testTag("beside"))
                    Text("本文", Modifier.weight(1f).testTag("text"))
                }
                Box(Modifier.ftutterImageSize(untouched, beside = false).testTag("untouched"))
                // A menu asks its content how wide it wants to be before it is laid out.
                Column(Modifier.width(IntrinsicSize.Max)) { Box(Modifier.ftutterImageSize(wide, beside = false).testTag("menu")) }
            }
        } }
        fun size(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().let { it.width.value to it.height.value }
        fun near(width: Float, height: Float, tag: String) {
            val (shownWidth, shownHeight) = size(tag)
            assertEquals(width, shownWidth, 1f, tag)
            assertEquals(height, shownHeight, 1f, tag)
        }
        near(300f, 150f, "above")
        near(200f, 100f, "beside")
        assertTrue(size("text").first >= 99f, "the text keeps its room")
        near(250f, 125f, "untouched")
        near(300f, 150f, "menu")
    }
}
