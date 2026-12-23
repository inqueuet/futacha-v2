package com.valoser.futacha.shared.util

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.ui.lazy.uniqueItemsIndexed
import com.valoser.futacha.shared.ui.lazy.uniqueKeyedItems
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/** Lazy keys made unique however rows repeat, and the lists built on them. */
@RunWith(RobolectricTestRunner::class)
class UniqueLazyKeysTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rowsWithNoRepeatsKeepTheirKeys() {
        val own = listOf("a", "b", "c")
        assertEquals(own, uniqueLazyKeys(own) { it })
        assertEquals(listOf("x", "y"), uniqueLazyTextKeys(listOf("x", "y")) { it })
    }

    @Test fun aRepeatGetsAKeyNoOtherRowHasOrCanGet() {
        // A repeat's key is checked against every row's own key, also one that looks like a made key.
        val made = uniqueLazyTextKeys(listOf("a", "a", "a\u0000repeat:1", "a")) { it }
        assertEquals(4, made.toSet().size)
        assertEquals(listOf("a", "a\u0000repeat:2", "a\u0000repeat:1", "a\u0000repeat:3"), made)
        // Keys of other kinds stay as they are on their first time.
        val numbers = uniqueLazyKeys(listOf(1, 1, 2)) { it }
        assertEquals(3, numbers.toSet().size)
        assertEquals(listOf<Any>(1, 2), listOf(numbers[0], numbers[2]))
        // Seeded random lists with many repeats: always as many keys as rows.
        val random = kotlin.random.Random(20261220)
        repeat(200) {
            val rows = List(random.nextInt(0, 40)) { "k${random.nextInt(0, 6)}" + if (random.nextBoolean()) "\u0000repeat:${random.nextInt(1, 4)}" else "" }
            assertEquals(rows.size, uniqueLazyKeys(rows) { it }.toSet().size, "$rows")
        }
    }

    @Test fun aMoveOfARepeatedRowMovesThatRow() {
        val rows = listOf("p" to 1, "p" to 2, "q" to 3)
        val keys = uniqueLazyKeys(rows) { it.first }
        // The second "p" (its own key made unique) goes to where "q" is.
        assertEquals(listOf(1, 3, 2), rows.movedByKey(keys[1], keys[2]) { it.first }.map { it.second })
    }

    @Test fun listsWithRepeatedRowsShowEveryRow() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            androidx.compose.foundation.layout.Column {
                LazyColumn(Modifier.height(200.dp)) {
                    uniqueItems(listOf("list", "list"), key = { it }) { Text(it) }
                    uniqueItemsIndexed(listOf("indexed", "indexed"), key = { _, row -> row }) { _, row -> Text(row) }
                    uniqueKeyedItems(listOf("keyed", "keyed"), key = { it }) { _, _, row -> Text(row) }
                }
                LazyVerticalGrid(GridCells.Fixed(2), Modifier.height(100.dp)) {
                    uniqueItems(listOf("grid", "grid"), key = { it }) { Text(it) }
                }
            }
        }}
        for (row in listOf("list", "indexed", "keyed", "grid")) assertEquals(2, compose.onAllNodesWithText(row).fetchSemanticsNodes().size, row)
    }
}
