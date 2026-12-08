package com.valoser.futacha.shared.state.room.rowset

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 12-S4 (design part 2, 5-1): the own-post map as rows - the rows a plan leaves read back as the normalized map (keys
 * and numbers in their order), a plan only touches the rows that differ, and appending one post is one row.
 */
class OwnPostRowsTest {
    private fun apply(current: List<OwnPostEntity>, target: Map<String, List<String>>): List<OwnPostEntity> {
        val plan = OwnPostRows.plan(current, target)
        val deleted = plan.deletes.map { it.threadKey to it.postNo }.toSet()
        val after = current.filter { (it.threadKey to it.postNo) !in deleted } + plan.inserts
        assertEquals(plan.rows.toSet(), after.toSet(), "the plan's deletes and inserts give its rows")
        assertEquals(after.size, after.map { it.threadKey to it.postNo }.toSet().size, "one row per key and number")
        assertEquals(after.size, after.map { it.insertedSeq }.toSet().size, "inserted_seq is unique")
        return after
    }

    @Test fun theRowsReadBackAsTheMapInItsOrder() {
        val map = linkedMapOf("b:3" to listOf("30", "31"), "a:1" to listOf("10"), "c:2" to listOf("22", "20", "21"))
        val rows = OwnPostRows.numbered(map)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), rows.map { it.insertedSeq })
        assertEquals(map.toList(), OwnPostRows.toMap(rows.shuffled(Random(1))).toList())
    }

    @Test fun emptyListsAndRepeatedNumbersAreWhatRowsCannotHold() {
        val map = linkedMapOf("a" to listOf("1", "1", "2"), "b" to emptyList(), "c" to listOf("3"))
        assertEquals(listOf("a" to listOf("1", "2"), "c" to listOf("3")), OwnPostRows.normalize(map).toList())
        assertEquals(OwnPostRows.normalize(map).toList(), OwnPostRows.toMap(OwnPostRows.numbered(map)).toList())
    }

    @Test fun appendingOnePostIsOneRow() {
        val start = OwnPostRows.numbered(linkedMapOf("a" to listOf("1", "2"), "b" to listOf("5")))
        val toKey = OwnPostRows.plan(start, linkedMapOf("a" to listOf("1", "2", "3"), "b" to listOf("5")))
        assertEquals(emptyList(), toKey.deletes)
        assertEquals(listOf(OwnPostEntity("a", "3", 4L)), toKey.inserts)
        val newKey = OwnPostRows.plan(start, linkedMapOf("a" to listOf("1", "2"), "b" to listOf("5"), "c" to listOf("9")))
        assertEquals(emptyList(), newKey.deletes)
        assertEquals(listOf(OwnPostEntity("c", "9", 4L)), newKey.inserts)
        val removed = OwnPostRows.plan(start, linkedMapOf("b" to listOf("5")))
        assertEquals(start.filter { it.threadKey == "a" }, removed.deletes)
        assertEquals(emptyList(), removed.inserts)
    }

    @Test fun aKeyMovedToTheFrontIsWrittenAgainAfterTheOthers() {
        val start = OwnPostRows.numbered(linkedMapOf("a" to listOf("1"), "b" to listOf("2")))
        val target = linkedMapOf("b" to listOf("2"), "a" to listOf("1"))
        assertEquals(target.toList(), OwnPostRows.toMap(apply(start, target)).toList())
    }

    @Test fun randomEditsAlwaysReadBackAsTheNormalizedMap() {
        val random = Random(20261205)
        var rows = emptyList<OwnPostEntity>()
        var map: Map<String, List<String>> = emptyMap()
        repeat(2_000) {
            val next = LinkedHashMap(map)
            when (random.nextInt(7)) {
                0 -> next["k${random.nextInt(12)}"] = (0 until random.nextInt(4)).map { "${random.nextInt(8)}" }
                1 -> next.keys.randomOrNull(random)?.let(next::remove)
                2 -> next.keys.randomOrNull(random)?.let { key -> next[key] = next.getValue(key) + "${random.nextInt(20)}" }
                3 -> next.keys.randomOrNull(random)?.let { key -> next[key] = next.getValue(key).shuffled(random) }
                4 -> next.keys.randomOrNull(random)?.let { key -> next[key] = next.getValue(key).drop(1) }
                5 -> {
                    val shuffled = next.entries.shuffled(random)
                    next.clear()
                    shuffled.forEach { next[it.key] = it.value }
                }
                else -> next.keys.randomOrNull(random)?.let { key ->
                    val value = next.remove(key)!!
                    next[key] = value
                }
            }
            rows = apply(rows, next)
            map = next
            assertEquals(OwnPostRows.normalize(map).toList(), OwnPostRows.toMap(rows).toList())
        }
        assertTrue(rows.all { it.insertedSeq > 0 })
    }
}
