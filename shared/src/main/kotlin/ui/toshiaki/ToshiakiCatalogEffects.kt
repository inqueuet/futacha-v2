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
import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.NonCancellable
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
    var items by catalogLoad.itemsState
    LaunchedEffect(items, catalogImagePhashRules, httpClient) {
        val client = httpClient
        if (client == null || catalogImagePhashRules.isEmpty()) {
            catalogImagePhashes = emptyMap()
            catalogImageNgProgress = null
        } else {
            val candidates = toshiakiCatalogPhashCandidates(items)
            // Image NG is optional. A storage failure (for example SQLITE_FULL)
            // must neither crash the app nor discard hashes computed here.
            val storedHashes = runSuspendCatchingPreservingCancellation {
                store.loadImagePhashes(candidates.map { classicImagePhashCachePreferenceKey(it.second) })
            }.onFailure { Logger.e("CompatibilityCatalog", "Failed to load image hashes", it) }
                .getOrDefault(emptyMap())
            val cached = toshiakiCatalogCachedPhashes(candidates, storedHashes)
            val missing = candidates.filterNot { (itemId, _) -> itemId in cached }
            catalogImagePhashes = cached
            if (missing.isEmpty()) {
                catalogImageNgProgress = null
                return@LaunchedEffect
            }
            catalogImageNgProgress = 0 to missing.size
            // New hashes are written in batches instead of one store write each.
            val unsaved = mutableMapOf<String, String>()
            suspend fun flushHashes() {
                if (unsaved.isEmpty()) return
                val batch = unsaved.toMap()
                unsaved.clear()
                runSuspendCatchingPreservingCancellation { store.saveImagePhashes(batch) }
                    .onFailure { Logger.e("CompatibilityCatalog", "Failed to save image hashes", it) }
            }
            // Hashes found before the batch budget runs out are kept (not discarded on timeout).
            val computed = mutableMapOf<String, String>()
            try {
                // Fetched concurrently (shared worker-slot helper); results arrive one at a
                // time in this coroutine, so `computed`/`unsaved` need no locking. Results
                // that arrive when the budget runs out or on cancellation are still handed here.
                val urlByItemId = missing.toMap()
                collectCompatImagePhashesConcurrently(
                    httpClient = client,
                    candidates = missing,
                    batchTimeoutMillis = TOSHIAKI_PHASH_BATCH_TIMEOUT_MILLIS,
                    requestTimeoutMillis = TOSHIAKI_PHASH_REQUEST_TIMEOUT_MILLIS,
                    publishEvery = 1,
                    continueAfterBudget = true,
                    cachedImageLoader = catalogPhashImageLoader,
                    fallbackImageUrl = { id -> items.firstOrNull { it.id == id }?.thumbnailUrl },
                    resolveMissingUrl = { id -> resolveCompatCatalogPhashUrl(items.firstOrNull { it.id == id }?.thumbnailUrl) {
                        effectiveRepository?.fetchOpImageUrl(board.originalUrl, id)
                    } },
                    onComputed = { itemId, phash ->
                        computed[itemId] = phash
                        urlByItemId[itemId]?.let { url ->
                            unsaved[classicImagePhashCachePreferenceKey(url)] = phash
                        }
                        if (unsaved.size >= TOSHIAKI_PHASH_SAVE_BATCH) flushHashes()
                    },
                    onPublish = { catalogImageNgProgress = computed.size to missing.size }
                )
            } finally {
                catalogImageNgProgress = null
                withContext(NonCancellable) { runCatching { flushHashes() } }
            }
            catalogImagePhashes = cached + computed
        }
    }
}
