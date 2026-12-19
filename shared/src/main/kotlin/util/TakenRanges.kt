package com.valoser.futacha.shared.util

/**
 * Ranges taken first come, first kept: a range that overlaps one already taken is refused. Kept by start in a sorted map,
 * so a try costs O(log n); [comparisons] counts the map's comparisons, for the test that n links cost n log n.
 */
class TakenRanges<T> {
    var comparisons = 0L
        private set
    private val byStart = java.util.TreeMap<Int, Pair<Int, T>>(Comparator { a, b -> comparisons++; a.compareTo(b) })

    fun isEmpty(): Boolean = byStart.isEmpty()

    /** Whether `[start, end)` overlaps a taken range. The taken ones never overlap, so only the last to start before [end] can. */
    fun touches(start: Int, end: Int): Boolean {
        if (start >= end) return false
        val before = byStart.lowerEntry(end) ?: return false
        return before.value.first > start
    }

    /** Takes `[start, end)` for [item] unless it is empty or overlaps a taken range; whether it was taken. */
    fun tryTake(start: Int, end: Int, item: T): Boolean {
        if (start >= end || touches(start, end)) return false
        byStart[start] = end to item
        return true
    }

    /** The item whose range covers [offset], or null. */
    fun at(offset: Int): T? {
        val entry = byStart.floorEntry(offset) ?: return null
        return entry.value.second.takeIf { offset < entry.value.first }
    }

    /** Each taken item, by start. */
    fun forEach(action: (T) -> Unit) {
        byStart.values.forEach { action(it.second) }
    }

    companion object {
        /** The [ranges] (which may overlap) as one set: whether a range touches any of them, in O(log n). */
        fun <T> covering(ranges: List<IntRange>, item: T): TakenRanges<T> {
            val merged = TakenRanges<T>()
            var start = -1
            var end = -1
            ranges.filter { !it.isEmpty() }.sortedBy { it.first }.forEach { range ->
                if (range.first <= end) {
                    end = maxOf(end, range.last + 1)
                } else {
                    if (end > start) merged.tryTake(start, end, item)
                    start = range.first
                    end = range.last + 1
                }
            }
            if (end > start) merged.tryTake(start, end, item)
            return merged
        }
    }
}
