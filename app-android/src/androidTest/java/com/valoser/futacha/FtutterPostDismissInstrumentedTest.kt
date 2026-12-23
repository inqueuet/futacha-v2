package com.valoser.futacha

import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader

import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.ui.board.IncomingSharedAttachment
import com.valoser.futacha.shared.ui.ftutter.*
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.ImageData
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The product's post sheet with real back/outside dismissal; send callbacks never use the network. */
class FtutterPostDismissInstrumentedTest {
    // The screen draws thumbnails through the app's image loader, which every host of it provides.
    private val testImageLoader by lazy {
        coil3.ImageLoader.Builder(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext).build()
    }
    @After fun shutDownTestImageLoader() = testImageLoader.shutdown()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var dismisses = 0
    private var submitted: FtutterPostInput? = null
    private val closeDrafts = mutableListOf<FtutterDraft>()
    private val initial = FtutterDraft(title = "題名", name = "名前", mail = "sage", comment = "閉じても残す本文")
    private val png = android.util.Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jN1sAAAAASUVORK5CYII=", 0)

    @After fun cleanup() {
        IncomingSharedAttachment.pending.value?.let(IncomingSharedAttachment::consume)
    }

    /** What the draft saves on close answer (the stored drafts may be full). */
    private var closeSave = com.valoser.futacha.shared.ui.ftutter.FtutterDraftSave.Saved

    private fun show(image: ImageData? = null, maxBytes: Long = 1_000_000) {
        image?.let(IncomingSharedAttachment::offer)
        rule.setContent { CompositionLocalProvider(LocalFutachaImageLoader provides testImageLoader) {
            var visible by remember { mutableStateOf(true) }
            FtutterTheme(null, FtutterBrightness.LIGHT) {
                if (visible) FtutterPostDialog(
                    FtutterPostTarget.Reply("test", "123"), "https://may.2chan.net/b/", "検証板",
                    initial, null, "TEST1234", false, BoardPostingCapabilities(maxBytes, setOf("png")),
                    AttachmentPickerPreference.ALWAYS_ASK, null, { "test" }, null,
                    onDeleteKeyChange = {},
                    onSaveDraft = { draft, announce -> if (announce) { closeDrafts.add(draft); closeSave } else com.valoser.futacha.shared.ui.ftutter.FtutterDraftSave.Saved },
                    onSend = { submitted = it; Result.success("456") },
                    onSent = { visible = false },
                    onDismiss = { dismisses++; visible = false },
                )
            }
        } }
        // 窓が出きってから操作する（出る前の戻るは、Espressoが窓のフォーカスを待って時々時間切れになった）。
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("ftutter-post-dialog").fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        if (image != null) {
            rule.onNodeWithText("共有された画像を添付").performScrollTo().performClick()
            if (image.bytes.size <= maxBytes) {
                rule.waitUntil(10_000) { rule.onAllNodesWithText(image.fileName).fetchSemanticsNodes().isNotEmpty() }
            }
        }
    }

    /**
     * Real Back keys to the focused window until what they should cause is seen. The sheet opens the keyboard on the
     * comment, so the first Back may only close the keyboard: press up to three times, each after the last one settled.
     */
    private fun realBack(done: () -> Boolean) {
        val device = androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation())
        repeat(3) {
            if (!done()) {
                device.pressBack()
                runCatching { rule.waitUntil(2_000) { done() } }
            }
        }
        rule.waitUntil(10_000) { done() }
    }

    /**
     * A draft the stored drafts refuse (or fail to write) does not close the sheet as if the text were kept: the person
     * is asked, goes back to the text, and only an explicit choice drops it.
     */
    @Test fun aRefusedDraftKeepsTheSheetOpenUntilThePersonDropsIt() =
        closingKeepsTheSheetOpenWhenTheDraftIsNotKept(com.valoser.futacha.shared.ui.ftutter.FtutterDraftSave.Refused)

    @Test fun aDraftThatFailedToBeWrittenKeepsTheSheetOpenToo() =
        closingKeepsTheSheetOpenWhenTheDraftIsNotKept(com.valoser.futacha.shared.ui.ftutter.FtutterDraftSave.Failed)

    private fun closingKeepsTheSheetOpenWhenTheDraftIsNotKept(answer: com.valoser.futacha.shared.ui.ftutter.FtutterDraftSave) {
        closeSave = answer
        show()
        realBack { rule.onAllNodesWithText("下書きを保存できませんでした").fetchSemanticsNodes().isNotEmpty() }
        rule.runOnIdle { assertEquals(0, dismisses) }
        rule.onNodeWithText("書き込みに戻る").performClick()
        rule.onNodeWithTag("ftutter-post-comment").performScrollTo().assertTextContains(initial.comment)
        realBack { rule.onAllNodesWithText("下書きを保存できませんでした").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ftutter-post-close-unsaved").performClick()
        rule.onNodeWithTag("ftutter-post-dialog").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(1, dismisses)
            assertEquals("asked to keep it each time", listOf(initial, initial), closeDrafts)
        }
    }

    @Test fun backWithImageAsksBeforeDiscardAndCancelKeepsTheActualAttachment() {
        show(ImageData(png, "retained.png"))
        // 12-4: real Back keys to the focused window; Espresso's pressBack picked the activity window and timed out (x86_64).
        realBack { rule.onAllNodesWithText("添付ファイルを破棄して閉じますか？").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("添付ファイルを破棄して閉じますか？").assertIsDisplayed()
        assertEquals(0, dismisses)
        assertTrue(closeDrafts.isEmpty())
        rule.onNodeWithText("キャンセル").performClick()
        rule.onNodeWithTag("ftutter-post-comment").performScrollTo().assertTextContains(initial.comment)
        rule.onNodeWithText("retained.png").performScrollTo().assertExists()
        rule.onNodeWithTag("ftutter-post-send").performClick()
        rule.waitUntil(5_000) { submitted != null }
        rule.runOnIdle {
            assertEquals(initial, submitted?.draft)
            assertEquals("retained.png", submitted?.image?.fileName)
            assertTrue(checkNotNull(submitted?.image).bytes.isNotEmpty())
            assertEquals(0, dismisses)
        }
    }

    @Test fun outsideWithHandwritingAsksAndBackFromConfirmationKeepsItUntilExplicitDiscard() {
        show(ImageData(png, "drawing_retained.png", isHandwriting = true))
        tapOutsideDialog()
        rule.onNodeWithText("添付ファイルを破棄して閉じますか？").assertIsDisplayed()
        assertEquals(0, dismisses)
        realBack { rule.onAllNodesWithText("添付ファイルを破棄して閉じますか？").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("添付ファイルを破棄して閉じますか？").assertDoesNotExist()
        rule.onNodeWithText("drawing_retained.png").performScrollTo().assertExists()
        tapOutsideDialog()
        rule.onNodeWithText("添付ファイルを破棄して閉じますか？").assertIsDisplayed()
        rule.onNodeWithText("破棄して閉じる").performClick()
        rule.onNodeWithTag("ftutter-post-dialog").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(1, dismisses)
            assertEquals(listOf(initial), closeDrafts)
            assertNull(submitted)
        }
    }

    @Test fun pendingCompressionAlsoNeedsConsentBeforeClosing() {
        show(ImageData(png, "pending.png"), maxBytes = 32)
        rule.onNodeWithText("容量を超えています。圧縮しますか？").performScrollTo().assertExists()
        tapOutsideDialog()
        rule.onNodeWithText("添付ファイルを破棄して閉じますか？").assertIsDisplayed()
        rule.onNodeWithText("キャンセル").performClick()
        rule.onNodeWithText("容量を超えています。圧縮しますか？").performScrollTo().assertExists()
        rule.runOnIdle { assertEquals(0, dismisses) }
    }

    @Test fun textOnlyBackStillSavesTheDraftAndClosesDirectly() {
        show()
        realBack { rule.onAllNodesWithTag("ftutter-post-dialog").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithTag("ftutter-post-dialog").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(1, dismisses)
            assertEquals(listOf(initial), closeDrafts)
            assertNull(submitted)
        }
    }

    /** A real tap on the dimmed screen above the sheet (the sheet is full width at the bottom). */
    private fun tapOutsideDialog() {
        rule.waitForIdle()
        val sheetTop = rule.onNodeWithTag("ftutter-post-dialog").fetchSemanticsNode().positionOnScreen.y
        assertTrue("no room above the sheet: $sheetTop", sheetTop > 40f)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val started = android.os.SystemClock.uptimeMillis()
        val x = rule.activity.resources.displayMetrics.widthPixels / 2f
        val outsideY = sheetTop / 2f
        val down = MotionEvent.obtain(started, started, MotionEvent.ACTION_DOWN, x, outsideY, 0)
        val up = MotionEvent.obtain(started, started + 60, MotionEvent.ACTION_UP, x, outsideY, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue(automation.injectInputEvent(down, true))
            assertTrue(automation.injectInputEvent(up, true))
        } finally {
            down.recycle()
            up.recycle()
        }
        rule.waitForIdle()
    }
}
