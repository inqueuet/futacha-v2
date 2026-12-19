package com.valoser.futacha.shared.watch

/** At most this many threads keep their count while a snapshot leaves them out (the snapshot itself has 20 or fewer). */
const val WATCH_COUNTS_OF_ABSENT_THREADS_MAX = 200

/**
 * The per-thread counts kept after a snapshot (the phone's last sent reply counts, the watch's read baselines): every
 * thread of [current], then the earlier counts of threads it left out, the most recently seen first, up to [max] in all.
 *
 * A snapshot leaves threads out that are still watched: past its 20-thread cap, or trimmed to fit the payload. Keeping
 * only the threads of the last snapshot, a thread left out once came back with no count: the phone sent all its replies
 * as old, the watch took them as read, and new replies were never shown. The order of the result is the order in which
 * the threads were last seen (oldest first), so the oldest absent ones go first when there are more than [max].
 */
fun <K, V> keepCountsOfAbsentThreads(previous: Map<K, V>, current: Map<K, V>, max: Int = WATCH_COUNTS_OF_ABSENT_THREADS_MAX): Map<K, V> {
    val absent = previous.entries.filter { (key, _) -> key !in current }
    val room = (max - current.size).coerceAtLeast(0)
    val kept = LinkedHashMap<K, V>()
    absent.takeLast(room).forEach { (key, value) -> kept[key] = value }
    current.forEach { (key, value) -> kept[key] = value }
    return kept
}
