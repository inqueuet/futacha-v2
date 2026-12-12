package com.valoser.futacha.shared.util

/**
 * A map that keeps the [maxSize] entries used last (Phase 14 stage 4, 11-S6: the standard LinkedHashMap in access
 * order, in place of three hand-written ones). Reading or writing an entry makes it the newest; a put over the limit
 * drops the oldest. Not thread-safe, like the ones it replaced.
 */
internal fun <K, V> lruMap(maxSize: Int): MutableMap<K, V> =
    object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxSize
    }
