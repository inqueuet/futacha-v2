package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The sheet sends what it showed when pressed, once, and records that same post however the send ends: the button came
 * back while the sent draft was cleared (the same post went twice), while the failure was recorded (an edit then went
 * into the record), and during a close (the close took the send away). Each save the sheet waits for is held here.
 */
@RunWith(RobolectricTestRunner::class)
class FtutterPostSendsOnceTest {
    @get:Rule val compose = createComposeRule()

    private class Saves {
        val asked = mutableListOf<Pair<FtutterDraft, Boolean>>()
        /** A save of a draft for which [hold] says true waits for [gate]; others answer [answer] at once. */
        var hold: (FtutterDraft, Boolean) -> Boolean = { _, _ -> false }
        var gate = CompletableDeferred<FtutterDraftSave>()
        var answer = FtutterDraftSave.Saved
        val saver = object : FtutterDraftSaver {
            override suspend fun save(draft: FtutterDraft, announce: Boolean): FtutterDraftSave {
                asked += draft to announce
                return if (hold(draft, announce)) gate.await() else answer
            }
            // As the app's: the clear after a send asks for the empty draft, over the sent one only.
            override suspend fun clearSent(sent: FtutterDraft) = save(FtutterDraft(), false)
        }
    }

    private class Ends {
        var sends = 0
        var dismisses = 0
        var draftKept = 0
        val failed = mutableListOf<FtutterDraft>()
    }

    private fun show(
        saves: Saves,
        ends: Ends,
        send: suspend () -> Result<String?> = { Result.success("456") },
        initial: FtutterDraft = FtutterDraft(comment = "本文"),
        quote: String? = null,
    ) {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            FtutterPostDialog(
                FtutterPostTarget.Reply("test", "123"), "https://may.2chan.net/b/", "検証板",
                initial, quote, "TEST1234", false, BoardPostingCapabilities(1_000, setOf("png")),
                AttachmentPickerPreference.ALWAYS_ASK, null, { "test" }, null,
                onDeleteKeyChange = {},
                onSaveDraft = saves.saver,
                onSend = { ends.sends++; send() },
                onSent = {},
                onSentDraftKept = { ends.draftKept++ },
                onDismiss = { ends.dismisses++ },
                onFailed = { _, draft, _ -> ends.failed += draft })
        }}
        compose.waitForIdle()
    }

    private fun sendButton() = compose.onNodeWithTag("ftutter-post-send")

    /** The send cannot be pressed: hidden (the sheet shows its sending state) or shown off. */
    private fun assertSendIsOff() {
        val nodes = compose.onAllNodesWithTag("ftutter-post-send").fetchSemanticsNodes()
        assertTrue(nodes.all { androidx.compose.ui.semantics.SemanticsProperties.Disabled in it.config }, "the send can be pressed")
    }

    /** Presses the send if it is there at all. */
    private fun pressSendIfShown() {
        if (compose.onAllNodesWithTag("ftutter-post-send").fetchSemanticsNodes().isNotEmpty()) sendButton().performClick()
        compose.waitForIdle()
    }

    @Test fun theSendStaysOffWhileTheSentDraftIsCleared() {
        val saves = Saves().apply { hold = { draft, _ -> draft == FtutterDraft() } }
        val ends = Ends()
        show(saves, ends)
        sendButton().performClick()
        compose.waitForIdle()
        assertEquals(1, ends.sends)
        assertSendIsOff()
        pressSendIfShown()
        assertEquals(1, ends.sends, "the same post went out twice")
        saves.gate.complete(FtutterDraftSave.Saved)
        compose.waitForIdle()
        assertSendIsOff()
        assertEquals(0, ends.draftKept)
    }

    /** A sent post whose draft could not be cleared says the text that comes back was sent. */
    @Test fun aSentPostWhoseDraftStaysSaysSo() {
        val saves = Saves().apply { hold = { draft, _ -> draft == FtutterDraft() } }
        val ends = Ends()
        show(saves, ends)
        sendButton().performClick()
        compose.waitForIdle()
        saves.gate.complete(FtutterDraftSave.Refused)
        compose.waitForIdle()
        assertEquals(1, ends.draftKept)
    }

    /** A failed send records the post that was sent, and the sheet stays sending while that is kept. */
    @Test fun aFailedSendRecordsThePostItSentAndSendsNothingMeanwhile() {
        val saves = Saves().apply { hold = { _, announce -> announce } }
        val ends = Ends()
        show(saves, ends, send = { Result.failure(IllegalStateException("拒否")) })
        sendButton().performClick()
        compose.waitForIdle()
        assertEquals(1, ends.sends)
        assertSendIsOff()
        pressSendIfShown()
        assertEquals(1, ends.sends, "sent again while the failure was kept")
        saves.gate.complete(FtutterDraftSave.Saved)
        compose.waitForIdle()
        assertEquals(listOf(FtutterDraft(comment = "本文")), ends.failed)
    }

    /** A draft that cannot be kept before the send stops it and says why; pressed again, the same text goes. */
    @Test fun aDraftThatCannotBeKeptFirstAsksForASecondPress() {
        val saves = Saves().apply { answer = FtutterDraftSave.Refused }
        val ends = Ends()
        show(saves, ends)
        sendButton().performClick()
        compose.waitForIdle()
        assertEquals(0, ends.sends)
        assertTrue(compose.onAllNodesWithText(FTUTTER_SEND_UNKEPT_DRAFT_MESSAGE).fetchSemanticsNodes().isNotEmpty())
        sendButton().performClick()
        compose.waitForIdle()
        assertEquals(1, ends.sends)
    }

    /** The second press is for the post that was told of: with any part of it changed, it is another post. */
    @Test fun thePostToldOfIsTheOneWithTheSamePictures() {
        val bytes = byteArrayOf(1, 2, 3) // the very bytes: a picture picked again is another one
        fun picture(name: String) = com.valoser.futacha.shared.util.SanitizedAttachment.forTest(
            com.valoser.futacha.shared.util.ImageData(bytes, name))
        fun told() = FtutterUnkeptPost(FtutterPostInput(FtutterDraft(comment = "本文"), picture("a.jpg"), "key"), listOf(picture("b.jpg")))
        assertEquals(told(), told())
        val others = listOf(
            told().copy(post = told().post.copy(image = picture("c.jpg"))), told().copy(post = told().post.copy(image = null)),
            told().copy(post = told().post.copy(draft = FtutterDraft(comment = "別"))), told().copy(aimogePictures = emptyList()))
        others.forEach { assertTrue(it != told()) }
    }

    /** Words typed while the close keeps the draft are kept too before the sheet goes; the send waits meanwhile. */
    @Test fun aCloseKeepsWhatWasTypedWhileItWaited() {
        val saves = Saves()
        val ends = Ends()
        show(saves, ends)
        // The first close save waits; later ones answer at once.
        saves.hold = { _, announce -> announce && saves.asked.count { it.second } == 1 }
        // The dark part above the sheet (its centre is under the sheet).
        compose.onNodeWithTag("ftutter-post-scrim").performTouchInput { click(androidx.compose.ui.geometry.Offset(centerX, 5f)) }
        compose.waitForIdle()
        assertTrue(saves.asked.any { it.second }, "the close did not start: ${saves.asked}")
        assertEquals(0, ends.dismisses, "closed at once: ${saves.asked}")
        assertSendIsOff()
        compose.onNodeWithTag("ftutter-post-comment").performTextInput("追記")
        compose.waitForIdle()
        saves.gate.complete(FtutterDraftSave.Saved)
        compose.waitForIdle()
        assertEquals(1, ends.dismisses)
        val lastClose = saves.asked.last { it.second }.first
        assertTrue(lastClose.comment.contains("追記"), "the sheet closed on the text taken before: ${saves.asked}")
        assertEquals(0, ends.sends)
    }

    /** The text a sheet opens with, a quote added, is kept as a draft without any typing. */
    @Test fun aQuoteTheSheetOpenedWithIsKept() {
        val saves = Saves()
        val ends = Ends()
        show(saves, ends, initial = FtutterDraft(), quote = ">引用\n")
        compose.mainClock.advanceTimeBy(FTUTTER_DRAFT_AUTOSAVE_DELAY_MS * 3)
        compose.waitForIdle()
        assertTrue(saves.asked.any { (draft, _) -> draft.comment == ">引用\n" }, "${saves.asked}")
    }
}
