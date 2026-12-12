package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 14 stage 4 (11-S6): [lowerHex] gives what the three hand-written forms it replaced gave, for every byte value
 * ("%02x".format, toString(16).padStart(2, '0'), a digit table).
 */
class HexSupportTest {
    private val everyByte = ByteArray(256) { it.toByte() }

    @Test fun sameAsTheHandWrittenForms() {
        val format = everyByte.joinToString("") { "%02x".format(it) }
        val padStart = everyByte.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val digits = "0123456789abcdef"
        val table = buildString { everyByte.forEach { val v = it.toInt() and 0xff; append(digits[v ushr 4]); append(digits[v and 15]) } }
        assertEquals(format, everyByte.lowerHex())
        assertEquals(padStart, everyByte.lowerHex())
        assertEquals(table, everyByte.lowerHex())
        assertEquals("", ByteArray(0).lowerHex())
    }
}
