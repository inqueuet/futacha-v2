package com.valoser.futacha.shared.state.room.rowset

/**
 * 12-S4 (design part 2, 5-1): futacha's own-post map (thread key -> post numbers, both in order) as own_post rows.
 *
 * The order lives in inserted_seq alone: read by inserted_seq, a key's numbers come in their order and the keys in the
 * order of their first row. Writing keeps every row whose place still holds and gives new rows numbers after the
 * largest - so adding a post (today's only frequent write: it appends one number to a key, or adds a key at the end)
 * is one row. A key whose kept rows would no longer be in order is written again from the end.
 *
 * Two things a map can hold and rows cannot: a key with no numbers (it reads as no key, as every reader of the map
 * already treats it) and the same number twice in one key (the second one is not kept; today's writer never stores it,
 * it drops duplicates ignoring case). [normalize] makes a map what its rows give back.
 */
internal object OwnPostRows {
    fun normalize(map: Map<String, List<String>>): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        map.forEach { (key, numbers) ->
            val kept = numbers.distinct()
            if (kept.isNotEmpty()) out[key] = kept
        }
        return out
    }

    fun toMap(rows: List<OwnPostEntity>): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        rows.sortedBy { it.insertedSeq }.forEach { row -> out.getOrPut(row.threadKey) { mutableListOf() } += row.postNo }
        return out
    }

    /** The rows of [map] numbered from [firstSeq] in order (the import). */
    fun numbered(map: Map<String, List<String>>, firstSeq: Long = 1L): List<OwnPostEntity> {
        var seq = firstSeq
        return normalize(map).flatMap { (key, numbers) -> numbers.map { OwnPostEntity(key, it, seq++) } }
    }

    class Plan(val deletes: List<OwnPostEntity>, val inserts: List<OwnPostEntity>, val rows: List<OwnPostEntity>)

    /** From [current] rows to the rows of [target] (normalized), keeping every row whose place still holds. */
    fun plan(current: List<OwnPostEntity>, target: Map<String, List<String>>): Plan {
        val byKey = current.groupBy { it.threadKey }.mapValues { (_, rows) -> rows.associate { it.postNo to it.insertedSeq } }
        var nextSeq = (current.maxOfOrNull { it.insertedSeq } ?: 0L) + 1
        var previousFirst = Long.MIN_VALUE
        val rows = ArrayList<OwnPostEntity>()
        normalize(target).forEach { (key, numbers) ->
            val old = byKey[key].orEmpty()
            val keptSeqs = numbers.mapNotNull { old[it] }
            val lastKept = numbers.indexOfLast { it in old }
            val keepable = keptSeqs.isNotEmpty() &&
                keptSeqs.zipWithNext().all { (a, b) -> a < b } &&
                numbers.withIndex().all { (index, number) -> number in old || index > lastKept } &&
                keptSeqs.first() > previousFirst
            val keyRows = if (keepable) {
                numbers.map { number -> OwnPostEntity(key, number, old[number] ?: nextSeq++) }
            } else {
                numbers.map { number -> OwnPostEntity(key, number, nextSeq++) }
            }
            previousFirst = keyRows.first().insertedSeq
            rows += keyRows
        }
        val wanted = rows.toHashSet()
        val existing = current.toHashSet()
        return Plan(
            deletes = current.filter { it !in wanted },
            inserts = rows.filter { it !in existing },
            rows = rows,
        )
    }
}
