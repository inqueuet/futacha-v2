package com.valoser.futacha.shared.mix

import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.util.launchAlwaysCleaning

internal data class MixCatalogState(
    val result: MixFetchResult? = null,
    val running: Boolean = false,
    val message: String? = null
)

/** Owns one visible catalog. Every request captures its inputs; obsolete responses cannot publish or cache. */
internal class MixCatalogSession(
    private val scope: CoroutineScope,
    private val cache: MixCatalogSessionCache,
    private val nowMillis: () -> Long,
    private val resolve: suspend (MixDefinition, List<BoardSummary>) -> ResolvedMix,
    private val fetch: suspend (ResolvedMix, Long) -> MixFetchResult,
    private val cacheNamespace: String = "default",
    private val isEnabled: () -> Boolean = { true },
    /** Where kept rows are put in order again (up to 800): never the screen's thread. */
    private val combineOn: kotlinx.coroutines.CoroutineDispatcher = com.valoser.futacha.shared.util.AppDispatchers.parsing,
) {
    private data class Request(val definition: MixDefinition, val boards: List<BoardSummary>)
    private var request: Request? = null
    private var activeRequest: Request? = null
    private var pendingOrder: Request? = null
    private var generation = 0L
    private var job: Job? = null
    private val mutableState = MutableStateFlow(MixCatalogState())
    val state = mutableState.asStateFlow()

    fun show(definition: MixDefinition, boards: List<BoardSummary>) {
        if (!isEnabled()) { close(); request = null; mutableState.value = MixCatalogState(); return }
        val next = Request(definition.copy(members = definition.members.toList()), boards.toList())
        if (next == request) return
        val trigger = if (request?.definition?.id == definition.id && request?.definition?.order != definition.order)
            MixRefreshTrigger.ORDER_CHANGED else MixRefreshTrigger.OPEN
        request = next
        val active = activeRequest
        if (state.value.running && active != null && active.boards == next.boards &&
            active.definition.copy(order = next.definition.order) == next.definition) {
            // Keep the current network work alive, but only the last requested order may run next.
            pendingOrder = next
            mutableState.value = MixCatalogState(running = true)
            return
        }
        pendingOrder = null
        start(next, trigger, keepResult = false)
    }

    fun refresh() {
        if (!isEnabled()) { close(); request = null; mutableState.value = MixCatalogState(); return }
        val current = request ?: return
        when (mixRefreshDecision(MixRefreshTrigger.MANUAL, state.value.running, null,
            cache.lastFinishedAt(current.definition.id), nowMillis(), cachedHasFailures = false)) {
            MixRefreshDecision.REFUSE_RUNNING -> return
            MixRefreshDecision.REFUSE_TOO_SOON -> {
                mutableState.value = state.value.copy(message = "少し待ってから更新してください")
                return
            }
            else -> start(current, MixRefreshTrigger.MANUAL, keepResult = true)
        }
    }

    private fun start(request: Request, trigger: MixRefreshTrigger, keepResult: Boolean) {
        val token = ++generation
        job?.cancel()
        activeRequest = request
        mutableState.value = MixCatalogState(result = state.value.result.takeIf { keepResult }, running = true)
        // Cleaned up however the job ends, also when it is cancelled before it starts (a newer start cancels it).
        job = scope.launchAlwaysCleaning(cleanUp = {
            if (token == generation) {
                activeRequest = null
                job = null
                val next = pendingOrder
                pendingOrder = null
                if (next != null && isEnabled()) start(next, MixRefreshTrigger.ORDER_CHANGED, keepResult = false)
                else mutableState.value = mutableState.value.copy(running = false)
            }
        }) {
            try {
                // The resolver loads persisted pauses first and checks their current expiry on EVERY request.
                val resolved = resolve(request.definition, request.boards)
                if (!isEnabled()) return@launchAlwaysCleaning
                val key = MixCacheKey(request.definition.id, request.definition.order, resolved.boards.map { it.url }, cacheNamespace)
                val cached = cache.get(key)
                val reuse = mixRefreshDecision(trigger, false, cached?.fetchedAt, null, nowMillis(),
                    cachedHasFailures = cached?.failures?.isNotEmpty() == true) == MixRefreshDecision.USE_CACHED
                val result = if (reuse) cached!!.onBoardsOf(resolved) else {
                    // Opened again, the list on show is the kept one: boards that do not answer keep their rows of it.
                    val earlier = state.value.result ?: cached?.onBoardsOf(resolved)
                    val fetched = fetch(resolved, token)
                    if (earlier == null || fetched.failures.isEmpty()) fetched
                    else kotlinx.coroutines.withContext(combineOn) { fetched.keepingRowsOfFailedBoards(earlier, request.definition.order) }
                }
                if (token != generation || pendingOrder != null || !isEnabled()) return@launchAlwaysCleaning
                if (!reuse) {
                    cache.put(key, result)
                    cache.markFinished(request.definition.id, nowMillis())
                }
                mutableState.value = MixCatalogState(result = result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (token == generation && pendingOrder == null) mutableState.value = mutableState.value.copy(
                    running = false, message = "まとめカタログを読み込めませんでした")
            }
        }
    }

    fun close() {
        ++generation
        pendingOrder = null
        activeRequest = null
        job?.cancel()
    }
}

/** The process cache is shared by modes, whose ids and names for the same address can differ. */
private fun MixFetchResult.onBoardsOf(resolved: ResolvedMix): MixFetchResult {
    val boardsByUrl = resolved.boards.associateBy { com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf(it.url) ?: it.url }
    return copy(skipped = resolved.skipped, entries = entries.mapNotNull { entry ->
        boardsByUrl[entry.key.boardUrl]?.let { entry.copy(board = it) }
    })
}

/**
 * This refresh with the rows [earlier] had of each board that did not answer: they stay on show beside the notice that says
 * so. A refresh with no answer at all (offline) emptied the list the person was reading.
 */
internal fun MixFetchResult.keepingRowsOfFailedBoards(earlier: MixFetchResult, order: MixOrderKind): MixFetchResult {
    val kept = earlier.entries.filter { it.key.boardUrl in failures }
    if (kept.isEmpty()) return this
    return copy(
        entries = MixOrder.order(entries + kept, order),
        cutByLimit = cutByLimit + earlier.cutByLimit.filter { it in failures },
    )
}
