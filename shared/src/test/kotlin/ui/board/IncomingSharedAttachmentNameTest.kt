package com.valoser.futacha.shared.ui.board

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.util.ImageData
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Owner 2026-12-08: 「共有された画像を添付」 shows which picture it attaches (all four modes share the button). */
@RunWith(RobolectricTestRunner::class)
class IncomingSharedAttachmentNameTest {
    @get:Rule val compose = createComposeRule()

    @AfterTest fun clear() { IncomingSharedAttachment.withdrawAfterFailedShare() }

    @Test fun aShortNameIsShownWhole() {
        assertEquals("photo.jpg", shortenSharedFileName("photo.jpg"))
        assertEquals("（photo.jpg）", incomingSharedNameSuffix("photo.jpg"))
        val exactly = "a".repeat(20) + ".jpg"
        assertEquals(exactly, shortenSharedFileName(exactly))
    }

    @Test fun aLongNameIsCutInTheMiddleAndKeepsItsExtension() {
        val name = "PXL_20261207_123456789_MP_portrait.jpg"
        val short = shortenSharedFileName(name)
        assertEquals(INCOMING_SHARED_NAME_MAX, short.codePointCount(0, short.length))
        assertTrue(short.startsWith("PXL_2026"), short)
        assertTrue(short.endsWith("portrait.jpg"), short)
        assertTrue("…" in short, short)
    }

    @Test fun anEmojiIsNeverSplitAndAStrangeExtensionIsNotKept() {
        val emoji = "😀".repeat(30) + ".png"
        val short = shortenSharedFileName(emoji)
        assertEquals(INCOMING_SHARED_NAME_MAX, short.codePointCount(0, short.length))
        assertTrue(short.endsWith("😀.png"), short)
        // No usable extension (none, or a long one): the whole name is cut in the middle.
        val noExtension = "x".repeat(40)
        assertEquals(INCOMING_SHARED_NAME_MAX, shortenSharedFileName(noExtension).length)
        val longExtension = "a.verylongextension" + "b".repeat(20)
        assertEquals(INCOMING_SHARED_NAME_MAX, shortenSharedFileName(longExtension).length)
    }

    @Test fun aShareWithoutANameShowsTheLabelOnly() {
        assertEquals("", incomingSharedNameSuffix("  "))
        assertEquals(INCOMING_SHARED_ATTACH_LABEL, incomingSharedAttachDescription(""))
    }

    @Test fun theButtonShowsTheNameAndAScreenReaderHearsItWhole() {
        val name = "PXL_20261207_123456789_MP_portrait.jpg"
        IncomingSharedAttachment.offer(ImageData(byteArrayOf(1, 2, 3), name))
        val attached = mutableListOf<ImageData>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { MaterialTheme { IncomingSharedAttachmentButton { attached += it; true } } }}
        compose.onNodeWithText(INCOMING_SHARED_ATTACH_LABEL).assertIsDisplayed()
        compose.onNodeWithText(incomingSharedNameSuffix(name)).assertIsDisplayed()
        compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("$INCOMING_SHARED_ATTACH_LABEL: $name"))
        ).assertExists().performClick()
        compose.waitForIdle()
        assertEquals(listOf(name), attached.map { it.fileName })
    }

    // Audit 2026-12-08 G17: the share was taken off before the form looked at it; a form that refused the picture (or
    // asked first whether to compress it) left nothing to attach again.
    @Test fun aPictureTheFormDidNotTakeStaysOffered() {
        val picture = ImageData(byteArrayOf(1, 2, 3), "shared.jpg")
        IncomingSharedAttachment.offer(picture)
        var takes = false
        var asked = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { MaterialTheme { IncomingSharedAttachmentButton { asked++; takes } } }}

        compose.onNodeWithText(INCOMING_SHARED_ATTACH_LABEL).performClick()
        compose.waitForIdle()
        assertEquals(1, asked)
        assertEquals(picture, IncomingSharedAttachment.pending.value, "a refused share was taken off")
        compose.onNodeWithText(INCOMING_SHARED_ATTACH_LABEL).assertIsDisplayed()

        takes = true
        compose.onNodeWithText(INCOMING_SHARED_ATTACH_LABEL).performClick()
        compose.waitForIdle()
        assertEquals(2, asked)
        assertEquals(null, IncomingSharedAttachment.pending.value, "a share the form took stayed offered")
    }

    @Test fun onANarrowScreenTheDiscardButtonStaysVisible() {
        IncomingSharedAttachment.offer(ImageData(byteArrayOf(1), "PXL_20261207_123456789_MP_portrait.jpg"))
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { MaterialTheme { Box(Modifier.width(240.dp)) { IncomingSharedAttachmentButton { true } } } }}
        compose.onNodeWithText("破棄").assertIsDisplayed()
        compose.onNodeWithText(INCOMING_SHARED_ATTACH_LABEL).assertIsDisplayed()
    }
}
