package com.valoser.futacha.shared.util

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What a public copy holds is checked: never empty where empty is no whole copy, never short of the size told. */
class CountedCopyTest {
    private fun copy(bytes: ByteArray, known: Long?, emptyIsWhole: Boolean) =
        copyCounted(ByteArrayInputStream(bytes), ByteArrayOutputStream(), CopyExpectation(known, emptyIsWhole), bufferSize = 2)

    @Test fun anEmptyCopyIsWholeOnlyWhereEmptyIs() {
        assertFailsWith<ShortCopyException> { copy(byteArrayOf(), null, emptyIsWhole = false) }
        assertFailsWith<ShortCopyException> { copy(byteArrayOf(), 0L, emptyIsWhole = false) }
        assertEquals(0L, copy(byteArrayOf(), 0L, emptyIsWhole = true))
        assertEquals(0L, copy(byteArrayOf(), null, emptyIsWhole = true))
    }

    /** At the buffer's edges: 1, exactly one buffer, one either side; short by one, and longer than told. */
    @Test fun aCopyOfAnotherSizeThanToldIsRefused() {
        for (size in listOf(1, 2, 3, 4)) {
            val bytes = ByteArray(size) { it.toByte() }
            assertEquals(size.toLong(), copy(bytes, size.toLong(), emptyIsWhole = false))
            assertEquals(size.toLong(), copy(bytes, null, emptyIsWhole = false))
            assertFailsWith<ShortCopyException> { copy(bytes, size + 1L, emptyIsWhole = false) }
            assertFailsWith<ShortCopyException> { copy(bytes, size - 1L, emptyIsWhole = true) }
        }
    }
}
