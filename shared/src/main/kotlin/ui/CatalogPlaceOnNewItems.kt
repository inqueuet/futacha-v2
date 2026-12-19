package com.valoser.futacha.shared.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember

/**
 * When a catalog gets a new list (a reload after coming back from a thread), keep the place by position, not by thread.
 * Lazy lists with keys follow the first visible thread; on a busy board (may) that thread has sunk toward the bottom of
 * the new catalog, so the list jumped to the old/isolated threads at the end (report 1447450829). The original apps keep
 * the scroll position. An empty list in between is ignored.
 *
 * The mark and the request are made in a [SideEffect]: only once the composition that saw the new list is applied,
 * and still before that frame's measure, so the request takes effect then (2026-12-15: they were made during
 * composition, and a composition thrown away left the list marked as seen, so its retry did not keep the place).
 */
@Composable
@NonRestartableComposable
internal fun KeepCatalogPlaceOnNewItems(
    items: List<*>,
    grid: LazyGridState? = null,
    list: LazyListState? = null,
    staggered: LazyStaggeredGridState? = null
) {
    val seen = remember(grid, list, staggered) { arrayOfNulls<Any>(1) }
    SideEffect {
        if (seen[0] === items || items.isEmpty()) return@SideEffect
        val first = seen[0] == null
        seen[0] = items
        if (first) return@SideEffect
        grid?.let { it.requestScrollToItem(it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) }
        list?.let { it.requestScrollToItem(it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) }
        staggered?.let { it.requestScrollToItem(it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) }
    }
}
