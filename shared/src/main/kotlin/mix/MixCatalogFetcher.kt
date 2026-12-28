package com.valoser.futacha.shared.mix

import com.valoser.futacha.shared.site.aimogeBoardShapeOf
import com.valoser.futacha.shared.site.boardSiteOf
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.util.SilenceLimitException
import com.valoser.futacha.shared.util.withSilenceLimit
import com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.network.statusCodeOrNull
import com.valoser.futacha.shared.parser.ParserException
import kotlinx.serialization.SerializationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

class MixCatalogFetcher(
    private val fetchPage: suspend (BoardSummary, CatalogMode) -> CatalogPageContent,
    private val perBoardLimit: Int = 80,
    private val concurrency: Int = 3,
    private val perBoardTimeoutMs: Long = 20_000,
    private val loadPause: suspend () -> Unit,
    private val nowMillis: () -> Long,
    /** 失敗の理由を決める。既定は例外の文字から。呼び出し側が statusCodeOrNull を使う形に差し替えられる。 */
    private val classify: (Throwable) -> MixFetchFailure = ::classifyMixFailure,
    /** 作られた時刻の表（時刻を答えるサイト：あいもげ、ふたボード）を取り出す。 */
    private val createdAtOf: (CatalogPageContent) -> Map<String, Long> = { emptyMap() },
    /** Where the pages are put together, timed and sorted (up to 800 rows): never the caller's (the screen's) thread. */
    private val combineOn: kotlinx.coroutines.CoroutineDispatcher = com.valoser.futacha.shared.util.AppDispatchers.parsing,
) {
    private class Fetched(val board: BoardSummary, val page: CatalogPageContent?, val failure: MixFetchFailure?)

    suspend fun fetch(mix: ResolvedMix, generation: Long): MixFetchResult {
        loadPause()
        val mode = mix.definition.order.fetchMode()
        val gate = Semaphore(concurrency)
        val fetched = coroutineScope {
            mix.boards.map { board ->
                async {
                    gate.withPermit {
                        try {
                            val page = withSilenceLimit(perBoardTimeoutMs) { fetchPage(board, mode) }
                            Fetched(board, page, null)
                        } catch (_: SilenceLimitException) {
                            Fetched(board, null, MixFetchFailure.TIMEOUT)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Fetched(board, null, classify(e))
                        }
                    }
                }
            }.awaitAll()
        }
        return kotlinx.coroutines.withContext(combineOn) { combine(mix, generation, mode, fetched) }
    }

    private fun combine(mix: ResolvedMix, generation: Long, mode: CatalogMode, fetched: List<Fetched>): MixFetchResult {
        val now = nowMillis()
        val failures = LinkedHashMap<String, MixFetchFailure>()
        val cut = LinkedHashSet<String>()
        val seen = HashSet<String>()
        val entries = ArrayList<MixEntry>()
        for (f in fetched) {
            val boardKey = storeCanonicalBoardUrlOf(f.board.url) ?: f.board.url
            val page = f.page ?: run { failures[boardKey] = f.failure ?: MixFetchFailure.UNKNOWN; continue }
            val items = if (page.items.size > perBoardLimit) { cut += boardKey; page.items.take(perBoardLimit) } else page.items
            val meaning = mixMeaningOf(mixSiteOf(boardKey), mode)
            val times: List<Pair<Long?, Boolean>> = when (meaning.times) {
                MixTimeSource.STATED_BY_SITE -> createdAtOf(page).let { stated -> items.map { stated[it.id] to false } }
                MixTimeSource.PICTURE_NAMES -> mixCreatedTimesByThreadNumber(items, now)
            }
            items.forEachIndexed { i, item ->
                val key = MixEntryKey(boardKey, item.id)
                if (seen.add(key.asString())) {
                    entries += MixEntry(f.board, item, key, times[i].first, times[i].second, i, items.size, meaning.count)
                }
            }
        }
        return MixFetchResult(generation, MixOrder.order(entries, mix.definition.order), cut, failures, mix.skipped, now)
    }
}

/** Where the time a thread was made is read from. */
internal enum class MixTimeSource { PICTURE_NAMES, STATED_BY_SITE }

/** What the rows of one site's catalog say: whose number the count is, and where the time is read from. */
internal class MixSiteMeaning(val count: MixCountKind, val times: MixTimeSource)

/**
 * With no `else`: a new site has to say both. ふたボード was taken for Futaba, so its reply counts were shown as そうだね, and
 * its threads, whose picture names are no times, had no age and stood last in the orders by age.
 */
internal fun mixMeaningOf(site: BoardSite, mode: CatalogMode): MixSiteMeaning = when (site) {
    // Futaba's own そうだね order puts the count of そうだね where the others have the replies.
    BoardSite.FUTABA -> MixSiteMeaning(if (mode == CatalogMode.So) MixCountKind.SOUDANE else MixCountKind.REPLIES, MixTimeSource.PICTURE_NAMES)
    BoardSite.AIMOGE, BoardSite.FUTABOARD -> MixSiteMeaning(MixCountKind.REPLIES, MixTimeSource.STATED_BY_SITE)
}

/** By the address alone: an あいもげ board is one also in a build where あいもげ is off. */
private fun mixSiteOf(boardUrl: String): BoardSite =
    if (aimogeBoardShapeOf(boardUrl) != null) BoardSite.AIMOGE else boardSiteOf(boardUrl)

internal fun classifyMixFailure(e: Throwable): MixFetchFailure {
    val code = e.statusCodeOrNull()
    val causes = generateSequence(e) { it.cause }.take(16).toList()
    val names = causes.map { it::class.simpleName.orEmpty() }
    return when {
        code == 429 -> MixFetchFailure.RATE_LIMITED
        code == 404 || code == 410 -> MixFetchFailure.NOT_FOUND
        code != null && code >= 500 -> MixFetchFailure.SERVER_ERROR
        causes.any { it is SerializationException || it is ParserException } ||
            names.any { it.contains("Parse", ignoreCase = true) } -> MixFetchFailure.PARSE
        names.any { it.contains("Network", ignoreCase = true) || it.contains("IOException") } -> MixFetchFailure.NETWORK
        else -> MixFetchFailure.UNKNOWN
    }
}
