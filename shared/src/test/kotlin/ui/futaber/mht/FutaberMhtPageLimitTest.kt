package com.valoser.futacha.shared.ui.futaber.mht

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The save side refuses exactly the pages the read side would refuse: a page that is saved is always read back. */
class FutaberMhtPageLimitTest {
    private fun file(htmlSize: Int): ByteArray {
        val boundary = FutaberMhtWriter.newBoundary(7)
        return FutaberMhtWriter.header(boundary, "題", "Tue, 06 Oct 2026 11:04:00 +0000", "https://may.2chan.net/b/res/1.htm", emptyList()) +
            FutaberMhtWriter.part(boundary, "text/html", "https://may.2chan.net/b/res/1.htm", ByteArray(htmlSize) { 'x'.code.toByte() }, "utf-8") +
            FutaberMhtWriter.end(boundary)
    }

    /** The largest page the save side lets through, found from the written size. */
    private val largest: Int = run {
        var low = 0
        var high = FUTABER_MHT_MAX_PAGE_SOURCE_BYTES
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (FutaberMhtWriter.pageIsReadBack(mid)) low = mid else high = mid - 1
        }
        low
    }

    @Test fun twentyFourMegabytesOfPageAreNotSavedAsTheyWouldNotBeRead() {
        assertFalse(FutaberMhtWriter.pageIsReadBack(24 * 1024 * 1024))
        assertTrue(largest in 23 * 1024 * 1024 until 25 * 1024 * 1024, "largest $largest")
    }

    @Test fun theLargestPageSavedIsReadBack() {
        assertEquals(largest, FutaberMhtReader.parse(file(largest)).htmlPart?.body?.size)
    }

    @Test fun thePagesPastItAreRefusedByTheReaderToo() {
        // The next sizes that make one more base64 group: refused when saving, and refused when read.
        val past = (largest + 1..largest + 3).first { !FutaberMhtWriter.pageIsReadBack(it) }
        val refused = generateSequence(past) { it + 57 }.first { FutaberMhtWriter.bodySize(it) > FUTABER_MHT_MAX_PAGE_SOURCE_BYTES + 4 }
        val failure = assertFailsWith<FutaberMhtFormatException> { FutaberMhtReader.parse(file(refused)) }
        assertEquals(FUTABER_MHT_PAGE_TOO_LARGE_MESSAGE, failure.message)
    }
}
