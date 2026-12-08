package com.valoser.futacha.shared.ui.futaber.mht

import kotlin.test.Test
import kotlin.test.assertEquals

class FutaberMhtVideoExtensionTest {
    @Test fun videosAreWrittenOutWithTheirOwnExtension() {
        assertEquals("mp4", FutaberMhtLibrary.extensionOf("video/mp4"))
        assertEquals("webm", FutaberMhtLibrary.extensionOf("video/webm"))
        assertEquals("jpg", FutaberMhtLibrary.extensionOf("image/jpeg"))
    }
}
