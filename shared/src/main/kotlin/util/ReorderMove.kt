package com.valoser.futacha.shared.util

/**
 * The list with the item whose key is [fromKey] moved to where the item [toKey] is: one move as Reorderable reports it
 * (Phase 14 stage 4, 11-4). Unchanged (the same list) when either key is missing or both are the same place.
 */
internal inline fun <T> List<T>.movedByKey(fromKey: Any?, toKey: Any?, keyOf: (T) -> Any?): List<T> {
    val from = indexOfFirst { keyOf(it) == fromKey }
    val to = indexOfFirst { keyOf(it) == toKey }
    if (from < 0 || to < 0 || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}
