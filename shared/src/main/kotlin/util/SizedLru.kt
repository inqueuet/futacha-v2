package com.valoser.futacha.shared.util

/**
 * A least-recently-used memory cache under two limits, [maxEntries] and [maxBytes] (the sizes [sizeOf] estimates). An item
 * that cannot fit alone is not kept and pushes nothing out: before, one over-long body evicted every other entry on its
 * way in and was then dropped itself, so a short body used again was built afresh. Not thread-safe: the owner holds its
 * own lock around each call. Keeps no copies; the bytes counted are the owner's estimate.
 */
internal class SizedLru<K, V>(private val maxEntries: Int, private val maxBytes: Long, private val sizeOf: (K, V) -> Long) {
    private class Kept<V>(val value: V, val bytes: Long)

    private val entries = LinkedHashMap<K, Kept<V>>()
    private var totalBytes = 0L

    val size: Int get() = entries.size
    val bytes: Long get() = totalBytes

    /** The value of [key], now the most recently used; null when not kept. */
    fun get(key: K): V? {
        val hit = entries.remove(key) ?: return null
        entries[key] = hit
        return hit.value
    }

    /** Takes [key] out; nothing when it is not kept. */
    fun remove(key: K) {
        entries.remove(key)?.let { totalBytes -= it.bytes }
    }

    /** Takes everything out. */
    fun clear() {
        entries.clear()
        totalBytes = 0L
    }

    /** Keeps [value] when it fits alone, evicting the least recently used for room; false (nothing changed) when it cannot. */
    fun put(key: K, value: V): Boolean {
        val itemBytes = sizeOf(key, value)
        if (maxEntries <= 0 || itemBytes > maxBytes) return false
        entries.remove(key)?.let { totalBytes -= it.bytes }
        while (entries.isNotEmpty() && (entries.size >= maxEntries || totalBytes + itemBytes > maxBytes)) {
            // The key is read before the removal (a removed entry of an iterator must not be read again).
            val eldest = entries.keys.first()
            totalBytes -= entries.remove(eldest)?.bytes ?: 0L
        }
        entries[key] = Kept(value, itemBytes)
        totalBytes += itemBytes
        return true
    }
}
