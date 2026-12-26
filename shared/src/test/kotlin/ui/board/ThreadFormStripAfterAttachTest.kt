package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.ThreadFormDialog

/**
 * The futacha form removes the place from an attachment it did not process itself (a draft's). S-5's switch
 * (「位置情報・EXIFを削除」) and its tests went with SanitizedAttachment step 3 (owner 2026-12-07: every attachment loses
 * its place). Since step 5 such a picture waits as the form's pending input (design 4-2) and the form takes it.
 */
@RunWith(RobolectricTestRunner::class)
class ThreadFormStripAfterAttachTest {
    @get:Rule val compose = createComposeRule()


    private fun ByteArray.has(text: String) = String(this, Charsets.ISO_8859_1).contains(text)

    private val latitude = "LATVALUE"

    /** A JPEG whose EXIF has IFD0 -> GPSInfo -> GPSLatitude (24 bytes holding [latitude]). */
    private fun gpsJpeg(): ByteArray {
        val t = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { t.write(v); t.write(v shr 8) }
        fun u32le(v: Long) { t.write(v.toInt()); t.write((v shr 8).toInt()); t.write((v shr 16).toInt()); t.write((v shr 24).toInt()) }
        t.write('I'.code); t.write('I'.code); u16(42); u32le(8)
        u16(1); u16(0x8825); u16(4); u32le(1); u32le(26); u32le(0)
        u16(1); u16(0x0002); u16(5); u32le(3); u32le(44); u32le(0)
        t.write((latitude + "_RATIONAL_DATA_24").toByteArray().copyOf(24))
        val body = "Exif\u0000\u0000".toByteArray() + t.toByteArray()
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
        val scan = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) + ByteArray(16) { it.toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app1 + scan
    }

    /**
     * The thread form showing [selected]'s value and [pending]'s restored picture; every attachment the form sets is added
     * to [selections].
     */
    private val imageLoader by lazy { coil3.ImageLoader.Builder(org.robolectric.RuntimeEnvironment.getApplication()).diskCache(null).build() }

    private fun showForm(
        selected: androidx.compose.runtime.MutableState<SanitizedAttachment?>,
        selections: MutableList<SanitizedAttachment?>,
        boardUrl: String = "https://may.2chan.net/b/",
        pending: androidx.compose.runtime.MutableState<ImageData?> = mutableStateOf(null),
    ) {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            androidx.compose.runtime.CompositionLocalProvider(com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader provides imageLoader) {
            ThreadFormDialog(
                draftKey = "test",
                title = "スレ立て", subtitle = null,
                attachmentPickerPreference = com.valoser.futacha.shared.util.AttachmentPickerPreference.entries.first(),
                preferredFileManagerPackage = null, emailPresets = emptyList(),
                comment = "", onCommentChange = {}, name = "", onNameChange = {}, email = "", onEmailChange = {},
                subject = "", onSubjectChange = {}, password = "", onPasswordChange = {},
                selectedImage = selected.value, onImageSelected = { selections += it; selected.value = it },
                pendingInput = pending.value, onPendingInputChange = { pending.value = it },
                onDismiss = {}, onSubmit = {}, onClear = {}, isSubmitEnabled = true, sendDescription = "送信",
                boardUrl = boardUrl,
            )
            }
        }}
    }

    /**
     * The attachment's processing finishes on Dispatchers.Default and comes back to the composition's test dispatcher.
     * After the other ui classes in the same JVM, waitUntil alone (it only idles the looper) did not run that
     * continuation within 30 s; waitForIdle each round runs it. Real time bounds the wait as before.
     */
    private fun idleUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 30_000_000_000L
        while (true) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "condition still not met after 30 s" }
            Thread.sleep(10)
        }
    }

    // Gemini 12-07 M-07: a draft's attachment, picked while the box was off, came back under the box shown on.
    @Test fun aFormOpenedWithTheBoxOnTakesThePlaceFromAnAttachmentItDidNotProcess() {
        val selections = mutableListOf<SanitizedAttachment?>()
        val kept = ImageData(gpsJpeg(), "draft.jpg")
        val pending = mutableStateOf<ImageData?>(kept)
        showForm(mutableStateOf(null), selections, pending = pending)
        idleUntil { selections.isNotEmpty() }
        val located = assertNotNull(selections.last())
        assertFalse(located.bytes.has(latitude))
        assertEquals(kept.bytes.size, located.bytes.size, "not re-encoded")
        assertNull(pending.value, "taken")
    }

    // Design 4-2 (a), version 4: the draft is read after the form opened (a slow read); the form still takes it.
    @Test fun aRestoredPictureArrivingAfterTheFormOpenedIsTaken() {
        val selections = mutableListOf<SanitizedAttachment?>()
        val selected = mutableStateOf<SanitizedAttachment?>(null)
        val pending = mutableStateOf<ImageData?>(null)
        showForm(selected, selections, pending = pending)
        compose.waitForIdle()
        assertTrue(selections.isEmpty())
        val kept = ImageData(gpsJpeg(), "draft.jpg")
        compose.runOnIdle { pending.value = kept }
        idleUntil { selections.isNotEmpty() }
        val located = assertNotNull(selected.value)
        assertFalse(located.bytes.has(latitude))
        assertNull(pending.value, "taken")
    }

    // Gemini 12-07 r2 R2-H1: on あいもげ the reopened draft's picture was skipped and went with its place.
    @Test fun anAimogeFormOpenedWithTheBoxOnTakesThePlaceToo() {
        com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true
        try {
            val selections = mutableListOf<SanitizedAttachment?>()
            val kept = ImageData(gpsJpeg(), "draft.jpg")
            showForm(mutableStateOf(null), selections, boardUrl = "https://nijiurachan.net/b/ai2/", pending = mutableStateOf(kept))
            idleUntil { selections.isNotEmpty() }
            val located = assertNotNull(selections.last())
            assertFalse(located.bytes.has(latitude))
            assertEquals(kept.bytes.size, located.bytes.size, "not re-encoded")
        } finally {
            com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = false
        }
    }

    /** A JPEG whose IFD0 has more GPSInfo entries (pointing nowhere) than the removal takes away. */
    private fun manyGpsEntriesJpeg(): ByteArray {
        val t = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { t.write(v); t.write(v shr 8) }
        fun u32le(v: Long) { t.write(v.toInt()); t.write((v shr 8).toInt()); t.write((v shr 16).toInt()); t.write((v shr 24).toInt()) }
        t.write('I'.code); t.write('I'.code); u16(42); u32le(8)
        u16(6)
        repeat(6) { u16(0x8825); u16(4); u32le(1); u32le(0xFFFF) }
        u32le(0)
        val body = "Exif\u0000\u0000".toByteArray() + t.toByteArray()
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
        val scan = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) + ByteArray(16) { it.toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app1 + scan
    }

    // Gemini 12-07 r2 R2-M05: a reopened draft's picture whose place could not be taken went as it was; it was then taken
    // off. SanitizedAttachment step 2 (N2): the place is taken by the check's second strip (or a redraw) and the picture
    // stays; the expectation changed with the behaviour.
    @Test fun aReopenedPictureWhosePlaceOneStripCannotFinishIsKeptWithoutIt() {
        val picture = ImageData(manyGpsEntriesJpeg(), "draft.jpg")
        assertTrue(com.valoser.futacha.shared.util.compatLocationLeft(
            com.valoser.futacha.shared.util.stripCompatLocationOnly(picture)), "one removal cannot finish it")
        val selections = mutableListOf<SanitizedAttachment?>()
        val selected = mutableStateOf<SanitizedAttachment?>(null)
        showForm(selected, selections, pending = mutableStateOf(picture))
        idleUntil { selections.isNotEmpty() }
        val kept = assertNotNull(selections.last(), "kept")
        assertFalse(com.valoser.futacha.shared.util.compatLocationLeft(kept.image), "without its place")
        assertEquals(kept, selected.value)
    }

    // R2-M05's case that remains: a picture whose place can be neither removed nor redrawn (IPTC place names in a JPEG
    // that does not decode) is taken off, never left to be sent as it was.
    @Test fun aReopenedPictureWhosePlaceCannotBeTakenIsTakenOff() {
        fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        val iptc = byteArrayOf(0x1C, 2, 90) + be16(5) + "OSAKA".toByteArray() + byteArrayOf(0)
        val resource = "8BIM".toByteArray() + be16(0x0404) + byteArrayOf(0, 0) + byteArrayOf(0, 0, 0, iptc.size.toByte()) + iptc
        val body = "Photoshop 3.0\u0000".toByteArray() + resource
        val app13 = byteArrayOf(0xFF.toByte(), 0xED.toByte()) + be16(body.size + 2) + body
        val scan = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) + ByteArray(16) { it.toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val picture = ImageData(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app13 + scan, "draft.jpg")
        assertTrue(com.valoser.futacha.shared.util.compatLocationLeft(picture))
        val selections = mutableListOf<SanitizedAttachment?>()
        val selected = mutableStateOf<SanitizedAttachment?>(null)
        // Design 4-2 (b): a restored picture that cannot be processed goes from the pending input too (else the draft's
        // save would write it back and every opening would try again).
        val pending = mutableStateOf<ImageData?>(picture)
        showForm(selected, selections, pending = pending)
        idleUntil { selections.isNotEmpty() }
        assertEquals(null, selections.last(), "taken off, never left to be sent as it was")
        assertEquals(null, selected.value)
        assertNull(pending.value, "not left to come back")
    }

    // Design 4-2 (c): a picture picked after a restored one replaces it (the attach buttons wait while the restored one
    // is processed, so the pick comes once the form took it or let it go); no restored input is left to win the draft.
    @Test fun aNewPickReplacesTheRestoredPicture() {
        val selections = mutableListOf<SanitizedAttachment?>()
        val selected = mutableStateOf<SanitizedAttachment?>(null)
        val pending = mutableStateOf<ImageData?>(ImageData(gpsJpeg(), "draft.jpg"))
        showForm(selected, selections, pending = pending)
        idleUntil { selections.isNotEmpty() }
        val shared = ImageData(gpsJpeg(), "shared.jpg", isHandwriting = true)
        IncomingSharedAttachment.offer(shared)
        try {
            compose.onNodeWithText("共有された画像を添付").performClick()
            idleUntil { selected.value?.fileName == "shared.jpg" }
            assertNull(pending.value)
            assertFalse(assertNotNull(selected.value).bytes.has(latitude))
        } finally {
            IncomingSharedAttachment.withdrawAfterFailedShare()
        }
    }

    /**
     * A picture attached, then a new pick that ends in a question (compress? あぷ小?), a refusal or a failed processing:
     * the earlier picture is never left as the attachment (a send went with the picture the person had replaced). A failed
     * processing cannot be made here (Robolectric decodes any bytes); FormProcessing has no way left to keep the earlier
     * picture on failure.
     */
    @Test fun aNewPickThatEndsInAQuestionARefusalOrAFailureTakesTheEarlierPictureOff() {
        val picks = listOf(
            "a picture over the board's limit (asks to compress)" to ImageData(ByteArray(9_000_000) { 1 }, "big.jpg"),
            "a video the board does not take (asks about あぷ小)" to ImageData(ByteArray(500) { 1 }, "clip.mp4"),
            "a video not even あぷ小 takes" to ImageData(ByteArray(3_100_000) { 1 }, "huge.mp4"),
            "a file of no taken type" to ImageData(ByteArray(10) { 1 }, "tool.exe"),
        )
        val earlier = SanitizedAttachment.forTest(ImageData(byteArrayOf(1, 2, 3), "earlier.png"))
        val selected = mutableStateOf<SanitizedAttachment?>(earlier)
        val selections = mutableListOf<SanitizedAttachment?>()
        showForm(selected, selections, boardUrl = "https://img.2chan.net/b/")
        var tried = 0
        for ((name, picked) in picks) {
            selected.value = earlier
            selections.clear()
            compose.waitForIdle()
            IncomingSharedAttachment.offer(picked)
            try {
                compose.onNodeWithText("共有された画像を添付").performClick()
                idleUntil { selections.isNotEmpty() }
                assertNull(selected.value, "$name: the earlier picture is still the attachment")
                // Close a question it asked, as the person would, before the next pick.
                compose.onAllNodesWithText("キャンセル").fetchSemanticsNodes().indices.forEach { _ ->
                    compose.onAllNodesWithText("キャンセル")[0].performClick()
                    compose.waitForIdle()
                }
                tried++
            } finally {
                IncomingSharedAttachment.withdrawAfterFailedShare()
            }
        }
        kotlin.test.assertEquals(picks.size, tried)
    }

    @Test fun aPictureWithItsPlaceTakenHasNoneLeft() {
        val located = com.valoser.futacha.shared.util.stripCompatLocationOnly(ImageData(gpsJpeg(), "a.jpg"))
        assertFalse(com.valoser.futacha.shared.util.compatLocationLeft(located))
        assertTrue(com.valoser.futacha.shared.util.compatLocationLeft(ImageData(gpsJpeg(), "a.jpg")))
    }

    // SanitizedAttachment step 3: the switch is gone from the form.
    @Test fun theFormHasNoLocationSwitch() {
        val form = java.io.File("src/main/kotlin/ui/board/thread/ThreadFormComponents.kt").readText()
        assertFalse(form.contains("thread-form-strip-metadata"))
        assertFalse(form.contains("stripImageMetadata"))
        assertFalse(java.io.File("src/main/kotlin/ui/board/FutachaPostToolbar.kt").readText().contains("stripOn"))
    }

    // Design 4-1: what the form processed itself (no place left) comes back as the same picture when the form is
    // reopened. Since step 5 it is not processed again at all (it is a SanitizedAttachment already).
    @Test fun aReopenedFormLeavesAPictureWithoutAPlaceAsItIs() {
        val processed = SanitizedAttachment.forTest(
            com.valoser.futacha.shared.util.stripCompatLocationOnly(ImageData(gpsJpeg(), "a.jpg"))
        )
        assertFalse(com.valoser.futacha.shared.util.compatLocationLeft(processed.image))
        val selections = mutableListOf<SanitizedAttachment?>()
        val selected = mutableStateOf<SanitizedAttachment?>(processed)
        showForm(selected, selections)
        compose.waitForIdle()
        assertTrue(selections.isEmpty(), "not processed again")
        assertTrue(selected.value === processed)
    }
}
