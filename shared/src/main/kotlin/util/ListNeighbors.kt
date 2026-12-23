package com.valoser.futacha.shared.util

/**
 * The item [offset] places from the first that [predicate] matches; null when none matches or the place is outside the
 * list. An index found by a search is -1 when nothing matches, and `getOrNull(index + 1)` then gave the first item: the
 * volume key opened the first tab, and toshiaki showed the first tab as the next of a thread that had none
 * (IndexOffsetArchitectureTest).
 */
inline fun <T> List<T>.neighborOf(offset: Int, predicate: (T) -> Boolean): T? {
    val index = indexOfFirst(predicate)
    return if (index < 0) null else getOrNull(index + offset)
}
