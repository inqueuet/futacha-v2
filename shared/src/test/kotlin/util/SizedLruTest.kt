package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An item that cannot fit alone pushes nothing out; one that fits evicts only the least recently used, and just enough. */
class SizedLruTest {
    private fun lru(maxEntries: Int = 2, maxBytes: Long = 128) = SizedLru<String, String>(maxEntries, maxBytes) { _, v -> v.length.toLong() }

    /** The audit's case: two short bodies in a 128-byte cache, one long body read once, the short ones are still there. */
    @Test fun aLongItemReadOnceKeepsTheShortOnes() {
        val cache = lru()
        assertTrue(cache.put("a", "x".repeat(10)))
        assertTrue(cache.put("b", "y".repeat(10)))
        assertFalse(cache.put("long", "z".repeat(129)))
        assertEquals("x".repeat(10), cache.get("a"))
        assertEquals("y".repeat(10), cache.get("b"))
        assertNull(cache.get("long"))
        assertEquals(20L, cache.bytes)
    }

    /** Just below, at and above the limit, in both orders. */
    @Test fun theLimitIsCheckedAtItsEdges() {
        for (size in listOf(127, 128, 129)) {
            val cache = lru(maxEntries = 3)
            assertTrue(cache.put("small", "s"))
            val kept = cache.put("item", "i".repeat(size))
            assertEquals(size <= 128, kept, "an item of $size")
            if (size <= 127) assertEquals("s", cache.get("small"), "both fit at $size")
            if (size > 128) assertEquals("s", cache.get("small"), "nothing pushed out at $size")
            assertTrue(cache.bytes <= 128)
        }
    }

    @Test fun theLeastRecentlyUsedGoesFirstAndOnlyAsMuchAsNeeded() {
        val cache = lru(maxEntries = 3, maxBytes = 30)
        cache.put("a", "a".repeat(10)); cache.put("b", "b".repeat(10)); cache.put("c", "c".repeat(10))
        cache.get("a") // used again: b is now the eldest
        assertTrue(cache.put("d", "d".repeat(10)))
        assertNull(cache.get("b"))
        assertEquals(3, cache.size)
        assertEquals(30L, cache.bytes)
        assertTrue(cache.put("a", "A")) // replaced: its old size is given back
        assertEquals(21L, cache.bytes)
    }

    @Test fun aCacheOfNoEntriesKeepsNothing() {
        val cache = lru(maxEntries = 0)
        assertFalse(cache.put("a", "a"))
        assertEquals(0, cache.size)
    }
}
