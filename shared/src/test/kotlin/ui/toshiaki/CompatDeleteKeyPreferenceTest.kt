package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertEquals

class CompatDeleteKeyPreferenceTest {
    @Test
    fun storedPostDeleteKey_prefersCommonApkKey() {
        assertEquals(
            "12345678",
            mapOf(
                TOSHIAKI_POST_DELETE_KEY_STORAGE_KEY to " 1234567890 ",
                "compat.lastDeleteKey" to "legacy"
            ).toshiakiStoredPostDeleteKey()
        )
    }

    @Test
    fun storedPostDeleteKey_readsTemporaryLegacyKey() {
        assertEquals(
            "legacy",
            mapOf("compat.lastDeleteKey" to " legacy ").toshiakiStoredPostDeleteKey()
        )
    }

    @Test
    fun postDeleteKeyForStorage_trimsAndClampsToApkLength() {
        assertEquals("12345678", toshiakiPostDeleteKeyForStorage(" 1234567890 "))
    }
}
