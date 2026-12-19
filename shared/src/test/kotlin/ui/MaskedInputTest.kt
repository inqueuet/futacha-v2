package com.valoser.futacha.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A refused edit of a masked field keeps the text, is told until the next edit within the limit, and is never cut. */
class MaskedInputTest {
    @Test fun aRefusalIsKeptUntilTheNextEditWithinTheLimit() {
        val key = MaskedInput(4, initial = "old")
        key.edit("12345")
        assertEquals("old", key.text, "refused whole, never cut")
        assertTrue(key.refused)
        assertEquals(maskedInputRefusal(4), key.refusal)
        key.edit("1234")
        assertEquals("1234", key.text)
        assertFalse(key.refused)
        assertNull(key.refusal)
        // Shown empty while refused, so entering the kept text again is an edit and ends the refusal.
        key.edit("12345")
        assertEquals("", key.shown)
        assertEquals("1234", key.text)
        key.edit("1234")
        assertFalse(key.refused)
        assertEquals("1234", key.shown)
        key.edit("12345")
        key.clear()
        assertEquals("", key.text)
        assertFalse(key.refused)
    }

    /** Just below, at and above the limit. */
    @Test fun theLimitIsCheckedAtItsEdges() {
        assertEquals(MaskedEdit("abc", refused = false), maskedEdit("", "abc", 4))
        assertEquals(MaskedEdit("abcd", refused = false), maskedEdit("", "abcd", 4))
        assertEquals(MaskedEdit("x", refused = true), maskedEdit("x", "abcde", 4))
        assertTrue("4" in maskedInputRefusal(4), "the limit is told")
    }
}
