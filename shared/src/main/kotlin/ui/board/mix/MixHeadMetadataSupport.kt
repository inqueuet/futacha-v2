package com.valoser.futacha.shared.ui.board.mix

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import com.valoser.futacha.shared.mix.MixEntry
import com.valoser.futacha.shared.ui.awaitShown
import com.valoser.futacha.shared.model.CatalogDisplayStyle
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.CatalogTitleCompletionPolicy
import com.valoser.futacha.shared.util.resolveCatalogTitleCompletionPolicy
import com.valoser.futacha.shared.util.shouldResolveCatalogThreadTitleFromHead
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import com.valoser.futacha.shared.ui.board.catalog.CatalogHeadAttempt
import com.valoser.futacha.shared.ui.board.catalog.catalogHeadNow
import com.valoser.futacha.shared.ui.board.catalog.isDue
import com.valoser.futacha.shared.ui.board.catalog.buildCatalogFallbackDisplayTitle
import com.valoser.futacha.shared.ui.board.catalog.buildCatalogHeadMetadataCacheKey

private const val MIX_HEAD_TIMEOUT_MS = 1_800L
internal const val MIX_HEAD_BATCH_SIZE = 12
internal const val MIX_HEAD_CONCURRENCY = 2

/**
 * The rows of a MIX whose title is to be completed from the thread head: visible, not done for this cache key (nor failed a moment ago), and
 * wanted by the row's own board policy. At most [MIX_HEAD_BATCH_SIZE] over the whole MIX, not per board.
 */
internal fun planMixHeadMetadata(
    entries: Map<String, MixEntry>,
    visibleKeys: List<String>,
    attempts: Map<String, CatalogHeadAttempt>,
    nowMillis: Long,
    policyOf: (String) -> CatalogTitleCompletionPolicy = ::resolveCatalogTitleCompletionPolicy
): List<MixEntry> = visibleKeys.asSequence().mapNotNull(entries::get).filter { e ->
    attempts[e.key.asString()].isDue(buildCatalogHeadMetadataCacheKey(e.board.url, e.item), nowMillis) &&
        shouldResolveCatalogThreadTitleFromHead(e.board.url, e.item.title, e.item.replyCount, policyOf(e.board.url))
}.take(MIX_HEAD_BATCH_SIZE).toList()

/**
 * Completes titles in batches ([plan] gives the next one from what is done, empty when nothing is left) while the
 * screen is [shown]: each request waits until the screen is shown, so a stopped screen starts none (the ones already
 * asked end, and their answers are kept), and once shown again the rest is asked where it stopped. Before, a stopped
 * screen whose composition stayed went on through every batch.
 */
internal suspend fun completeMixHeadTitles(
    shown: androidx.compose.runtime.State<Boolean>,
    plan: () -> List<MixEntry>,
    /** Null when the title could not be fetched. */
    resolve: suspend (MixEntry) -> String?,
    /** Keeps what came of each, also of those that failed: [plan] must not give them again at once. */
    keep: (List<Pair<MixEntry, String?>>) -> Unit,
) {
    while (true) {
        shown.awaitShown()
        val pending = plan()
        if (pending.isEmpty()) break
        val results = coroutineScope {
            val gate = Semaphore(MIX_HEAD_CONCURRENCY)
            pending.map { e ->
                async {
                    gate.withPermit {
                        shown.awaitShown()
                        e to resolve(e)
                    }
                }
            }.awaitAll()
        }
        keep(results)
    }
}

@Composable
internal fun rememberMixHeadMetadataTitles(
    entries: List<MixEntry>,
    repository: BoardRepository,
    displayStyle: CatalogDisplayStyle,
    gridState: LazyGridState,
    listState: LazyListState,
    resolveHeadMetadata: Boolean,
    headerOffset: Int = 0,
    visibleEntries: List<MixEntry> = entries
): Map<String, String> {
    val titles = remember(repository) { mutableStateMapOf<String, String>() }
    val attempts = remember(repository) { mutableStateMapOf<String, CatalogHeadAttempt>() }
    val byKey = remember(entries) { entries.associateBy { it.key.asString() } }
    val active = remember(entries) { byKey.mapValues { (_, e) -> buildCatalogHeadMetadataCacheKey(e.board.url, e.item) } }
    val shown = com.valoser.futacha.shared.ui.rememberScreenShown()
    LaunchedEffect(active) {
        titles.keys.retainAll(active.keys)
        attempts.keys.retainAll(active.keys)
        attempts.filter { (k, v) -> active[k] != v.key }.keys.toList().forEach { titles.remove(it); attempts.remove(it) }
    }
    LaunchedEffect(entries, visibleEntries, repository, displayStyle, gridState, listState, resolveHeadMetadata) {
        if (!resolveHeadMetadata) return@LaunchedEffect
        snapshotFlow {
            val scrolling = if (displayStyle == CatalogDisplayStyle.Grid) gridState.isScrollInProgress else listState.isScrollInProgress
            val indices = if (displayStyle == CatalogDisplayStyle.Grid) gridState.layoutInfo.visibleItemsInfo.map { it.index }
                else listState.layoutInfo.visibleItemsInfo.map { it.index }
            indices.mapNotNull { visibleEntries.getOrNull(it - headerOffset)?.key?.asString() } to scrolling
        }.distinctUntilChanged().collectLatest { (visible, scrolling) ->
            if (scrolling) return@collectLatest
            completeMixHeadTitles(
                shown = shown,
                plan = { planMixHeadMetadata(byKey, visible, attempts, catalogHeadNow()) },
                resolve = { e ->
                    val policy = resolveCatalogTitleCompletionPolicy(e.board.url)
                    try {
                        withSilenceLimitOrNull(MIX_HEAD_TIMEOUT_MS) {
                            repository.resolveCatalogDisplayTitle(e.board.url, e.item, policy.allowFallbackHeadScan)
                        }?.takeIf { it.isNotBlank() }
                    } catch (error: CancellationException) { throw error } catch (_: Throwable) { null }
                },
                keep = { results ->
                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                        results.forEach { (e, t) ->
                            val k = e.key.asString()
                            val ck = buildCatalogHeadMetadataCacheKey(e.board.url, e.item)
                            if (active[k] == ck) {
                                titles[k] = t ?: buildCatalogFallbackDisplayTitle(e.item)
                                attempts[k] = CatalogHeadAttempt.of(ck, found = t != null, nowMillis = catalogHeadNow())
                            }
                        }
                    }
                },
            )
        }
    }
    return titles
}
