package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import com.valoser.futacha.shared.text.decodeBase64Lenient

/** Phase 14 stage 4 (11-S6): the three steps the two hand-written lenient decoders took, in [decodeBase64Lenient]. */
class LenientBase64Test {
    private val bytes = byteArrayOf(0xfb.toByte(), 0xff.toByte(), 0xbf.toByte(), 0x41, 0x42)

    @Test fun readsStandardUrlSafeAndUnpadded() {
        assertContentEquals(bytes, decodeBase64Lenient("+/+/QUI="))   // standard
        assertContentEquals(bytes, decodeBase64Lenient("-_-_QUI="))   // URL-safe letters
        assertContentEquals(bytes, decodeBase64Lenient("-_-_QUI"))    // URL-safe without padding
        assertContentEquals(bytes, decodeBase64Lenient("+/+/QUI"))    // standard without padding
        assertContentEquals(ByteArray(0), decodeBase64Lenient(""))
    }

    @Test fun nullWhenNothingReads() {
        assertNull(decodeBase64Lenient("@@@@"))
        assertNull(decodeBase64Lenient("QUI=QUI="))
        assertNull(decodeBase64Lenient("+/+/ QUI="))                   // whitespace is the caller's to remove
    }
}
