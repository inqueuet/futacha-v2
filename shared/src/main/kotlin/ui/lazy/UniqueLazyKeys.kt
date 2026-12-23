package com.valoser.futacha.shared.ui.lazy

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridItemScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.runtime.Composable
import com.valoser.futacha.shared.util.uniqueLazyKeys

/** [LazyListScope.items] with keys made unique by [uniqueLazyKeys]. */
inline fun <T> LazyListScope.uniqueItems(
    items: List<T>,
    noinline key: (item: T) -> Any,
    noinline contentType: (item: T) -> Any? = { null },
    crossinline itemContent: @Composable LazyItemScope.(item: T) -> Unit,
) {
    val keys = uniqueLazyKeys(items, key)
    items(count = items.size, key = { keys[it] }, contentType = { contentType(items[it]) }) { itemContent(items[it]) }
}

/** [LazyListScope.itemsIndexed] with keys made unique by [uniqueLazyKeys]. */
inline fun <T> LazyListScope.uniqueItemsIndexed(
    items: List<T>,
    noinline key: (index: Int, item: T) -> Any,
    noinline contentType: (index: Int, item: T) -> Any? = { _, _ -> null },
    crossinline itemContent: @Composable LazyItemScope.(index: Int, item: T) -> Unit,
) {
    var at = 0
    val keys = uniqueLazyKeys(items) { item -> key(at++, item) }
    items(count = items.size, key = { keys[it] }, contentType = { contentType(it, items[it]) }) { itemContent(it, items[it]) }
}

/**
 * [uniqueItemsIndexed] that hands each row its key as well, for a part that must use the row's very key: a reorderable
 * row (`ReorderableItem(state, key = rowKey)`), whose moves are then made by the same keys (`movedByKey`).
 */
inline fun <T> LazyListScope.uniqueKeyedItems(
    items: List<T>,
    noinline key: (item: T) -> Any,
    noinline contentType: (item: T) -> Any? = { null },
    crossinline itemContent: @Composable LazyItemScope.(index: Int, rowKey: Any, item: T) -> Unit,
) {
    val keys = uniqueLazyKeys(items, key)
    items(count = items.size, key = { keys[it] }, contentType = { contentType(items[it]) }) { itemContent(it, keys[it], items[it]) }
}

/** [LazyGridScope.items] with keys made unique by [uniqueLazyKeys]. */
inline fun <T> LazyGridScope.uniqueItems(
    items: List<T>,
    noinline key: (item: T) -> Any,
    noinline span: (LazyGridItemSpanScope.(item: T) -> GridItemSpan)? = null,
    noinline contentType: (item: T) -> Any? = { null },
    crossinline itemContent: @Composable LazyGridItemScope.(item: T) -> Unit,
) {
    val keys = uniqueLazyKeys(items, key)
    items(
        count = items.size,
        key = { keys[it] },
        span = span?.let { s -> { index: Int -> s(items[index]) } },
        contentType = { contentType(items[it]) },
    ) { itemContent(items[it]) }
}

/** [LazyStaggeredGridScope.items] with keys made unique by [uniqueLazyKeys]. */
inline fun <T> LazyStaggeredGridScope.uniqueItems(
    items: List<T>,
    noinline key: (item: T) -> Any,
    noinline contentType: (item: T) -> Any? = { null },
    noinline span: ((item: T) -> StaggeredGridItemSpan)? = null,
    crossinline itemContent: @Composable LazyStaggeredGridItemScope.(item: T) -> Unit,
) {
    val keys = uniqueLazyKeys(items, key)
    items(
        count = items.size,
        key = { keys[it] },
        contentType = { contentType(items[it]) },
        span = span?.let { s -> { index: Int -> s(items[index]) } },
    ) { itemContent(items[it]) }
}
