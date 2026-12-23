package com.valoser.futacha.shared.util

/**
 * The list with the item whose key is [fromKey] moved to where the item [toKey] is: one move as Reorderable reports it
 * (Phase 14 stage 4, 11-4). Unchanged (the same list) when either key is missing or both are the same place. The keys
 * are the rows' keys made unique by [uniqueLazyKeys], as the reorderable list shows them.
 */
internal fun <T> List<T>.movedByKey(fromKey: Any?, toKey: Any?, keyOf: (T) -> Any): List<T> {
    // The rows' keys as the list shows them (uniqueKeyedItems): a repeated key is told apart the same way here.
    val keys = uniqueLazyKeys(this, keyOf)
    val from = keys.indexOf(fromKey)
    val to = keys.indexOf(toKey)
    if (from < 0 || to < 0 || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}
