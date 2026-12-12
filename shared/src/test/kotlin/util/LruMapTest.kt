package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Phase 14 stage 4 (11-S6): what the three hand-written LRU maps did, which [lruMap] keeps — the oldest dropped over the
 * limit, a read or a write making an entry the newest, a put returning the previous value, putAll one put at a time,
 * and containsKey leaving the order alone.
 */
class LruMapTest {
    @Test fun keepsTheEntriesUsedLast() {
        val map = lruMap<String, Int>(3)
        map["a"] = 1; map["b"] = 2; map["c"] = 3
        assertEquals(1, map["a"])                // a is now the newest
        map["d"] = 4                             // b, the oldest, goes
        assertEquals(listOf("c", "a", "d"), map.keys.toList())
        assertEquals(3, map.put("c", 30))         // the previous value; c is now the newest
        assertEquals(listOf("a", "d", "c"), map.keys.toList())
        map.containsKey("a")                     // no change of order
        map.putAll(linkedMapOf("e" to 5, "f" to 6))
        assertEquals(listOf("c", "e", "f"), map.keys.toList())
        assertNull(map["a"])
        assertEquals(30, map.remove("c"))
        assertEquals(listOf("e", "f"), map.keys.toList())
    }

    @Test fun aLimitOfZeroKeepsNothing() {
        val map = lruMap<String, Int>(0)
        map["a"] = 1
        assertEquals(0, map.size)
    }
}
