@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import coil3.ImageLoader
@Composable
internal fun ToshiakiCatalogPhashEffect(
    board: ClassicBoard,
    catalogLoad: ToshiakiCatalogLoadState,
    catalogImagePhashRules: List<ClassicNgRule>,
    catalogPhashImageLoader: ImageLoader,
    effectiveRepository: BoardRepository?,
    httpClient: FutachaHttp?,
    store: ClassicStore,
) {
    var catalogImageNgProgress by catalogLoad.catalogImageNgProgressState
    var catalogImagePhashes by catalogLoad.catalogImagePhashesState
    val items by catalogLoad.itemsState
    LaunchedEffect(items, catalogImagePhashRules, httpClient) {
        val client = httpClient
        if (client == null || catalogImagePhashRules.isEmpty()) {
            catalogImagePhashes = emptyMap()
            catalogImageNgProgress = null
        } else {
            val candidates = withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { toshiakiCatalogPhashCandidates(items) }
            catalogImageNgProgress = null
            val thumbnails = items.associate { it.id to it.thumbnailUrl }
            try {
                findImagePhashes(client, store, "CompatibilityCatalog", candidates,
                    fetch = ImagePhashFetch(
                        cachedImageLoader = catalogPhashImageLoader,
                        fallbackImageUrl = thumbnails::get,
                        resolveMissingUrl = { id -> resolveCompatCatalogPhashUrl(thumbnails[id]) { effectiveRepository?.fetchOpImageUrl(board.originalUrl, id) } },
                    ),
                    onComputed = { _, _, done, wanted -> catalogImageNgProgress = done to wanted },
                ) { catalogImagePhashes = it.hashes }
            } finally {
                catalogImageNgProgress = null
            }
        }
    }
}
