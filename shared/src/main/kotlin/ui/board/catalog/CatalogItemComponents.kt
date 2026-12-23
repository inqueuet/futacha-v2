package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.image.gridCellSide
import com.valoser.futacha.shared.ui.image.pictureBoxPx
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.EmbeddedHtmlContent
import com.valoser.futacha.shared.model.EmbeddedHtmlPlacement
import com.valoser.futacha.shared.model.matchedWatchWords
import com.valoser.futacha.shared.ui.board.EmbeddedHtmlSection
import com.valoser.futacha.shared.ui.board.FutachaPullRefreshBox
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogGrid(
    items: List<CatalogItem>,
    embeddedHtml: List<EmbeddedHtmlContent>,
    board: BoardSummary?,
    watchWords: List<String>,
    onThreadSelected: (CatalogItem) -> Unit,
    onRefresh: () -> Unit,
    isRefreshing: Boolean,
    gridColumns: Int,
    gridState: LazyGridState,
    resolvedHeadTitles: Map<String, String>,
    resolveHeadMetadata: Boolean,
    modifier: Modifier = Modifier,
    /** MIX only: one entry per item, same order. Rows then take their own board, key, label and watch words. */
    mixEntries: List<com.valoser.futacha.shared.mix.MixEntry>? = null,
    mixNowMillis: Long = 0L,
    mixWatchWordsOf: (com.valoser.futacha.shared.mix.MixEntry) -> List<String> = { watchWords }
) {
    val currentSelection = androidx.compose.runtime.rememberUpdatedState(onThreadSelected)
    val stableSelection = remember { { item: CatalogItem -> currentSelection.value(item) } }
    val lazyItemKeys = remember(board?.id, board?.url, items, mixEntries) {
        buildCatalogItemLazyKeys(
            boardIdentity = board?.id?.ifBlank { board.url } ?: "unknown-board",
            items = items,
            boardIdentityAt = mixEntries?.let { rows -> { index: Int -> rows.getOrNull(index)?.board?.id.orEmpty() } }
        )
    }
    com.valoser.futacha.shared.ui.KeepCatalogPlaceOnNewItems(items, grid = gridState)
    FutachaPullRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        isAtBottom = { !gridState.canScrollForward },
        modifier = modifier.fillMaxSize()
    ) {
        val columns = catalogGridColumnsShown(gridColumns, mix = mixEntries != null)
        // Measured once for the grid, not in each cell: the cell's own size is what its picture is asked for.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val cellPx = pictureBoxPx(gridCellSide(maxWidth, columns, GRID_GAP, (GRID_SIDE + GRID_INSET) * 2))
            LazyVerticalGrid(
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = GRID_SIDE),
                columns = GridCells.Fixed(columns),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(GRID_GAP),
                contentPadding = PaddingValues(start = GRID_INSET, end = GRID_INSET, top = 8.dp, bottom = 8.dp)
            ) {
                if (embeddedHtml.any { it.placement == EmbeddedHtmlPlacement.Header }) {
                    item(
                        key = "catalog-embedded-html-header",
                        span = { GridItemSpan(maxLineSpan) }
                    ) {
                        EmbeddedHtmlSection(
                            snippets = embeddedHtml,
                            placement = EmbeddedHtmlPlacement.Header,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                gridItemsIndexed(items = items, key = { index, _ -> lazyItemKeys[index] }) { index, catalogItem ->
                    val mixEntry = mixEntries?.getOrNull(index)
                    val rowWords = if (mixEntry != null) mixWatchWordsOf(mixEntry) else watchWords
                    CatalogCard(
                        item = catalogItem,
                        boardUrl = mixEntry?.board?.url ?: board?.url,
                        resolvedDisplayTitle = resolvedHeadTitles[mixEntry?.key?.asString() ?: catalogItem.id],
                        resolveHeadMetadata = resolveHeadMetadata,
                        matchedWatchWords = remember(catalogItem.title, rowWords) { catalogItem.matchedWatchWords(rowWords) },
                        pictureSizePx = cellPx,
                        onClick = { stableSelection(catalogItem) },
                        cellLabel = mixEntry?.let { com.valoser.futacha.shared.mix.mixCellLabel(it, mixNowMillis) },
                        countOverride = mixEntry?.let { com.valoser.futacha.shared.mix.mixCountOverride(it) }
                    )
                }
                if (embeddedHtml.any { it.placement == EmbeddedHtmlPlacement.Footer }) {
                    item(
                        key = "catalog-embedded-html-footer",
                        span = { GridItemSpan(maxLineSpan) }
                    ) {
                        EmbeddedHtmlSection(
                            snippets = embeddedHtml,
                            placement = EmbeddedHtmlPlacement.Footer,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

private val GRID_SIDE = 8.dp
private val GRID_INSET = 4.dp
private val GRID_GAP = 4.dp

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogList(
    items: List<CatalogItem>,
    embeddedHtml: List<EmbeddedHtmlContent>,
    board: BoardSummary?,
    watchWords: List<String>,
    onThreadSelected: (CatalogItem) -> Unit,
    onRefresh: () -> Unit,
    isRefreshing: Boolean,
    listState: LazyListState,
    resolvedHeadTitles: Map<String, String>,
    resolveHeadMetadata: Boolean,
    modifier: Modifier = Modifier,
    /** MIX only: one entry per item, same order. Rows then take their own board, key, label and watch words. */
    mixEntries: List<com.valoser.futacha.shared.mix.MixEntry>? = null,
    mixNowMillis: Long = 0L,
    mixWatchWordsOf: (com.valoser.futacha.shared.mix.MixEntry) -> List<String> = { watchWords }
) {
    val currentSelection = androidx.compose.runtime.rememberUpdatedState(onThreadSelected)
    val stableSelection = remember { { item: CatalogItem -> currentSelection.value(item) } }
    val lazyItemKeys = remember(board?.id, board?.url, items, mixEntries) {
        buildCatalogItemLazyKeys(
            boardIdentity = board?.id?.ifBlank { board.url } ?: "unknown-board",
            items = items,
            boardIdentityAt = mixEntries?.let { rows -> { index: Int -> rows.getOrNull(index)?.board?.id.orEmpty() } }
        )
    }
    com.valoser.futacha.shared.ui.KeepCatalogPlaceOnNewItems(items, list = listState)
    FutachaPullRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        isAtBottom = { !listState.canScrollForward },
        modifier = modifier.fillMaxSize()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
        ) {
            if (embeddedHtml.any { it.placement == EmbeddedHtmlPlacement.Header }) {
                item(key = "catalog-embedded-html-header") {
                    EmbeddedHtmlSection(
                        snippets = embeddedHtml,
                        placement = EmbeddedHtmlPlacement.Header,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            itemsIndexed(items = items, key = { index, _ -> lazyItemKeys[index] }) { index, catalogItem ->
                val mixEntry = mixEntries?.getOrNull(index)
                val rowWords = if (mixEntry != null) mixWatchWordsOf(mixEntry) else watchWords
                CatalogListItem(
                    item = catalogItem,
                    boardUrl = mixEntry?.board?.url ?: board?.url,
                    resolvedDisplayTitle = resolvedHeadTitles[mixEntry?.key?.asString() ?: catalogItem.id],
                    resolveHeadMetadata = resolveHeadMetadata,
                    matchedWatchWords = remember(catalogItem.title, rowWords) { catalogItem.matchedWatchWords(rowWords) },
                    onClick = { stableSelection(catalogItem) },
                    cellLabel = mixEntry?.let { com.valoser.futacha.shared.mix.mixCellLabel(it, mixNowMillis) },
                    countOverride = mixEntry?.let { com.valoser.futacha.shared.mix.mixCountOverride(it) }
                )
            }
            if (embeddedHtml.any { it.placement == EmbeddedHtmlPlacement.Footer }) {
                item(key = "catalog-embedded-html-footer") {
                    EmbeddedHtmlSection(
                        snippets = embeddedHtml,
                        placement = EmbeddedHtmlPlacement.Footer,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
