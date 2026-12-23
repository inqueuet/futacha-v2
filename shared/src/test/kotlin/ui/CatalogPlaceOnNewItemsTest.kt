package com.valoser.futacha.shared.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A catalog keeps its place by position when a new list comes, in the three kinds of list (2026-12-15: the place was
 * asked for during composition; now after it, in a SideEffect). The first visible thread moves far down in the new list,
 * so a list following keys would jump.
 */
@RunWith(RobolectricTestRunner::class)
class CatalogPlaceOnNewItemsTest {
    @get:Rule val compose = createComposeRule()

    private fun rows(prefix: String, count: Int) = List(count) { "$prefix$it" }

    /**
     * The old list with its 30th row moved 30 rows down: near enough for a list following keys to find it (it looks
     * only near the old place), so without the request the list would move with the thread.
     */
    private fun reordered(old: List<String>) = old.filterIndexed { i, _ -> i != 30 }.toMutableList().apply { add(60, old[30]) }

    private enum class Kind { LIST, GRID, STAGGERED }

    private fun run(kind: Kind, steps: (set: (List<String>) -> Unit, first: () -> Int) -> Unit) {
        val items = mutableStateOf(rows("t", 200))
        val list = LazyListState()
        val grid = LazyGridState()
        val staggered = LazyStaggeredGridState()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val current = items.value
            when (kind) {
                Kind.LIST -> {
                    KeepCatalogPlaceOnNewItems(current, list = list)
                    LazyColumn(Modifier.size(300.dp, 400.dp), state = list) {
                        items(current, key = { it }) { Text(it, Modifier.height(40.dp)) }
                    }
                }
                Kind.GRID -> {
                    KeepCatalogPlaceOnNewItems(current, grid = grid)
                    LazyVerticalGrid(GridCells.Fixed(1), Modifier.size(300.dp, 400.dp), state = grid) {
                        items(current, key = { it }) { Text(it, Modifier.height(40.dp)) }
                    }
                }
                Kind.STAGGERED -> {
                    KeepCatalogPlaceOnNewItems(current, staggered = staggered)
                    LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(1), Modifier.size(300.dp, 400.dp), state = staggered) {
                        items(current, key = { it }) { Text(it, Modifier.height(40.dp)) }
                    }
                }
            }
        }}
        compose.runOnIdle {
            val _ = when (kind) {
                Kind.LIST -> list.requestScrollToItem(30)
                Kind.GRID -> grid.requestScrollToItem(30)
                Kind.STAGGERED -> staggered.requestScrollToItem(30)
            }
        }
        compose.waitForIdle()
        val first = {
            when (kind) {
                Kind.LIST -> list.firstVisibleItemIndex
                Kind.GRID -> grid.firstVisibleItemIndex
                Kind.STAGGERED -> staggered.firstVisibleItemIndex
            }
        }
        steps({ next -> compose.runOnIdle { items.value = next }; compose.waitForIdle() }, first)
    }

    private fun aNewListKeepsThePlace(kind: Kind) = run(kind) { set, first ->
        assertEquals(30, first(), "$kind before")
        set(reordered(rows("t", 200)))
        assertEquals(30, first(), "$kind: a new list keeps the position, not the thread")
    }

    private fun theSameListAgainKeepsThePlace(kind: Kind) = run(kind) { set, first ->
        val next = reordered(rows("t", 200))
        set(next)
        set(next)
        assertEquals(30, first(), "$kind: the same list")
        set(reordered(next))
        assertEquals(30, first(), "$kind: and another after it")
    }

    private fun rowsAddedOnTopKeepThePosition(kind: Kind) = run(kind) { set, first ->
        set(rows("new", 5) + rows("t", 200))
        assertEquals(30, first(), "$kind: new rows on top")
    }

    @Test fun aNewListKeepsThePlaceInAList() = aNewListKeepsThePlace(Kind.LIST)
    @Test fun aNewListKeepsThePlaceInAGrid() = aNewListKeepsThePlace(Kind.GRID)
    @Test fun aNewListKeepsThePlaceInAStaggeredGrid() = aNewListKeepsThePlace(Kind.STAGGERED)
    @Test fun theSameListAgainKeepsThePlaceInAList() = theSameListAgainKeepsThePlace(Kind.LIST)
    @Test fun theSameListAgainKeepsThePlaceInAGrid() = theSameListAgainKeepsThePlace(Kind.GRID)
    @Test fun theSameListAgainKeepsThePlaceInAStaggeredGrid() = theSameListAgainKeepsThePlace(Kind.STAGGERED)
    @Test fun rowsAddedOnTopKeepThePositionInAList() = rowsAddedOnTopKeepThePosition(Kind.LIST)
    @Test fun rowsAddedOnTopKeepThePositionInAGrid() = rowsAddedOnTopKeepThePosition(Kind.GRID)
    @Test fun rowsAddedOnTopKeepThePositionInAStaggeredGrid() = rowsAddedOnTopKeepThePosition(Kind.STAGGERED)
}
