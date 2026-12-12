package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import com.valoser.futacha.shared.ui.picker.clipboardImageCandidateOrder

class ClipboardImageCandidateOrderTest {
    // Audit 62: only the first item with an address was tried; a picture second on the clipboard was never seen.
    @Test fun aPictureLaterOnTheClipboardIsTriedFirst() {
        assertEquals(listOf(1, 0), clipboardImageCandidateOrder(listOf("text/plain", "image/png")))
        assertEquals(listOf(2, 1, 0), clipboardImageCandidateOrder(listOf("application/pdf", null, "IMAGE/JPEG")))
        // Several pictures keep their order; every item is still offered, each checked by its bytes.
        assertEquals(listOf(0, 2, 1), clipboardImageCandidateOrder(listOf("image/gif", "text/html", "image/webp")))
        assertEquals(emptyList(), clipboardImageCandidateOrder(emptyList()))
    }
}
