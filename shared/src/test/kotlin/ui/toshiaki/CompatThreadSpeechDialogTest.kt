package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals

class CompatThreadSpeechDialogTest {
    @Test
    fun reloadCountdownMatchesTheReferenceFormattedString() {
        assertEquals("自動リロードまで30秒", toshiakiReadAloudReloadTimer(30))
        assertEquals("自動リロードまで5秒", toshiakiReadAloudReloadTimer(5))
        assertEquals("自動リロードまで0秒", toshiakiReadAloudReloadTimer(-1))
    }
}
