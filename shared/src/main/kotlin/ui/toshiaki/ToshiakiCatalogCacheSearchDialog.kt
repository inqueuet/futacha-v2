@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.http.*
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.text.normalizeCompatSearchText
import com.valoser.futacha.shared.network.readBoundedHttpResponseText
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.ArchiveSearchScope
import com.valoser.futacha.shared.network.extractArchiveSearchScope
import com.valoser.futacha.shared.network.searchInqueuetArchiveThreads
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.coroutines.cancellation.CancellationException

private const val LEGACY_COMPAT_CATALOG_CACHE_SEARCH_URL =
    "https://futabaapp.xsrv.jp/api/search/"
private const val LEGACY_COMPAT_CACHE_USER_AGENT =
    "Apache-FutachaHttp/4.4.1 (java 1.4)"
internal const val TOSHIAKI_CACHE_SEARCH_HISTORY_KEY =
    "compat.catalog.cacheSearchKeywordHistory"
private const val TOSHIAKI_CACHE_SEARCH_HISTORY_MAX_STORED = 50
private const val TOSHIAKI_CACHE_SEARCH_HISTORY_MAX_SUGGESTIONS = 10
private const val TOSHIAKI_CACHE_SEARCH_RESPONSE_MAX_BYTES = 2 * 1024 * 1024
private val toshiakiCatalogCacheThreadIdRegex = Regex("/res/(\\d+)\\.html?")
private val toshiakiCatalogCacheWhitespaceRegex = Regex("\\s+")

internal enum class ToshiakiCatalogCacheSearchMode { OR, AND }

internal fun toshiakiCatalogCacheSearchModeLabel(mode: ToshiakiCatalogCacheSearchMode): String = when (mode) {
    ToshiakiCatalogCacheSearchMode.OR -> "OR検索"
    ToshiakiCatalogCacheSearchMode.AND -> "AND検索"
}

/** The original reference app's server-side catalog-cache search, kept separate from archive search. */
@Composable
internal fun ToshiakiCatalogCacheSearchDialog(
    httpClient: FutachaHttp?,
    store: ClassicStore,
    boardKey: String,
    boardUrl: String,
    localHistory: List<ClassicHistoryEntry> = emptyList(),
    initialSearchHistory: List<String> = emptyList(),
    onSearchHistoryChanged: (List<String>) -> Unit = {},
    onDismiss: () -> Unit,
    onOpenThread: (CatalogItem) -> Unit
) {
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(ToshiakiCatalogCacheSearchMode.OR) }
    var baseResults by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    // Which search terms each locally cached thread body contains. Bodies themselves are never
    // retained (hundreds of decoded threads were ~60MB); a mode switch only needs these flags.
    var bodyTermMatches by remember { mutableStateOf<ToshiakiCacheBodyTermMatches>(emptyMap()) }
    var searchedTerms by remember { mutableStateOf<List<ToshiakiCacheSearchTerm>>(emptyList()) }
    var modeFilterJob by remember { mutableStateOf<Job?>(null) }
    var results by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var searchedQuery by remember { mutableStateOf("") }
    var searchHistory by remember(initialSearchHistory) {
        mutableStateOf(normalizeCompatCacheSearchHistory(initialSearchHistory.joinToString("\n")))
    }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var searchFailure by remember { mutableStateOf<String?>(null) }

    fun applyMode(nextMode: ToshiakiCatalogCacheSearchMode) {
        mode = nextMode
        val base = baseResults
        val terms = searchedTerms
        val matches = bodyTermMatches
        modeFilterJob?.cancel()
        modeFilterJob = scope.launch {
            results = withContext(AppDispatchers.parsing) {
                filterLegacyCompatCatalogCacheByTermMatches(base, terms, nextMode, matches)
            }
            error = searchFailure
        }
    }

    fun runSearch(keyword: String = query) {
        if (loading) return
        val normalized = cleanCompatCacheSearchKeyword(keyword)
        if (normalized.isBlank()) {
            error = "検索語を入力してください"
            return
        }
        loading = true
        modeFilterJob?.cancel()
        error = null
        searchFailure = null
        scope.launch {
            try {
                val terms = toshiakiCacheSearchTerms(normalized)
                val localMatches = loadCompatCacheSearchBodyTermMatches(store, localHistory, boardKey, terms)
                val remoteMatches = mutableMapOf<String, MutableSet<Int>>()
                var remoteFailure: Throwable? = null
                val remoteResult = httpClient?.let {
                    searchCompatCatalogCacheRemote(it, boardUrl, normalized, onRemoteTermMatch = { id, term ->
                        terms.forEachIndexed { index, candidate ->
                            if (candidate.raw == term) remoteMatches.getOrPut(id) { mutableSetOf() }.add(index)
                        }
                    }, onRemoteFailure = { remoteFailure = it })
                }
                val allMatches = localMatches.toMutableMap()
                remoteMatches.forEach { (id, indices) -> allMatches[id] = allMatches[id].orEmpty() + indices }
                val fetched = remoteResult?.getOrDefault(emptyList()).orEmpty()
                val searchMode = mode
                val (merged, filtered) = withContext(AppDispatchers.parsing) {
                    val mergedResults = mergeCompatCacheSearchResultsByTermMatches(
                        remoteResults = fetched,
                        localHistory = localHistory,
                        boardKey = boardKey,
                        terms = terms,
                        bodyTermMatches = allMatches
                    )
                    mergedResults to filterLegacyCompatCatalogCacheByTermMatches(
                        mergedResults,
                        terms,
                        searchMode,
                        allMatches
                    )
                }
                modeFilterJob?.cancel()
                bodyTermMatches = allMatches
                searchedTerms = terms
                baseResults = merged
                results = if (mode == searchMode) {
                    filtered
                } else {
                    withContext(AppDispatchers.parsing) {
                        filterLegacyCompatCatalogCacheByTermMatches(merged, terms, mode, allMatches)
                    }
                }
                searchedQuery = normalized
                searchHistory = rememberCompatCacheSearchKeyword(searchHistory, normalized)
                onSearchHistoryChanged(searchHistory)
                searchFailure = when {
                    remoteFailure != null -> "一部の検索に失敗しました。結果をすべて確認できませんでした"
                    remoteResult?.isFailure == true -> remoteResult.exceptionOrNull()?.message ?: "過去スレ検索に失敗しました"
                    httpClient == null -> "通信機能を初期化できませんでした"
                    else -> null
                }
                error = searchFailure
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                results = emptyList()
                searchFailure = failure.message ?: "過去スレ検索に失敗しました"
                error = searchFailure
            } finally {
                loading = false
            }
        }
    }

    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("過去スレ検索") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = query,
                        onValueChange = { query = it.take(200) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("スレッド名・キーワード") },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "検索語を消去")
                                }
                            }
                        }
                    )
                    TextButton(enabled = !loading, onClick = { runSearch() }) { Text("検索") }
                }
                val suggestions = toshiakiCacheSearchSuggestions(searchHistory, query)
                if (suggestions.isNotEmpty() && !loading) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp)
                    ) {
                        itemsIndexed(suggestions, key = { index, suggestion -> "suggestion:$suggestion:$index" }) { _, suggestion ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = {
                                        query = suggestion
                                        runSearch(suggestion)
                                    },
                                    modifier = Modifier.weight(1f).padding(vertical = 0.dp)
                                ) {
                                    Text(suggestion, modifier = Modifier.fillMaxWidth(), maxLines = 1)
                                }
                                IconButton(
                                    onClick = {
                                        searchHistory = searchHistory.filterNot { it == suggestion }
                                        onSearchHistoryChanged(searchHistory)
                                    }
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "$suggestion を検索履歴から削除")
                                }
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        enabled = !loading,
                        selected = mode == ToshiakiCatalogCacheSearchMode.OR,
                        onClick = { applyMode(ToshiakiCatalogCacheSearchMode.OR) },
                        modifier = Modifier.toshiakiControlLabel(toshiakiCatalogCacheSearchModeLabel(ToshiakiCatalogCacheSearchMode.OR))
                    )
                    Text(toshiakiCatalogCacheSearchModeLabel(ToshiakiCatalogCacheSearchMode.OR), Modifier.toshiakiLabelReadByControl())
                    RadioButton(
                        enabled = !loading,
                        selected = mode == ToshiakiCatalogCacheSearchMode.AND,
                        onClick = { applyMode(ToshiakiCatalogCacheSearchMode.AND) },
                        modifier = Modifier.toshiakiControlLabel(toshiakiCatalogCacheSearchModeLabel(ToshiakiCatalogCacheSearchMode.AND))
                    )
                    Text(toshiakiCatalogCacheSearchModeLabel(ToshiakiCatalogCacheSearchMode.AND), Modifier.toshiakiLabelReadByControl())
                }
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                }
                error?.let { Text(it) }
                if (!loading && error == null && searchedQuery.isNotBlank() && results.isEmpty()) {
                    Text("一致する過去スレが見つかりません")
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
                ) {
                    itemsIndexed(results, key = { index, item -> "${item.threadUrl}:$index" }) { _, item ->
                        TextButton(
                            onClick = { onDismiss(); onOpenThread(item) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(item.title.orEmpty().ifBlank { "No.${item.id}" }, maxLines = 2)
                                Text("No.${item.id} / ${item.replyCount}レス", maxLines = 1)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
    ) }
}

/**
 * The reference app searches its local thread database as well as the remote
 * cache service, then applies AND/OR to that stable combined base list.
 */
internal fun mergeCompatCacheSearchResults(
    remoteResults: List<CatalogItem>,
    localHistory: List<ClassicHistoryEntry>,
    boardKey: String,
    query: String,
    bodyTextByThreadId: Map<String, String> = emptyMap()
): List<CatalogItem> = mergeCompatCacheSearchResultsNormalized(
    remoteResults = remoteResults,
    localHistory = localHistory,
    boardKey = boardKey,
    query = query,
    normalizedBodyTextByThreadId = bodyTextByThreadId.mapValues { normalizeCompatSearchText(it.value) }
)

/** A search term with its search-normalized form, normalized once per search. */
internal class ToshiakiCacheSearchTerm(val raw: String) {
    val normalized: String = normalizeCompatSearchText(raw)
}

/**
 * [mergeCompatCacheSearchResults] for bodies that are already
 * search-normalized; each title and term is also normalized only once.
 */
internal fun mergeCompatCacheSearchResultsNormalized(
    remoteResults: List<CatalogItem>,
    localHistory: List<ClassicHistoryEntry>,
    boardKey: String,
    query: String,
    normalizedBodyTextByThreadId: Map<String, String>
): List<CatalogItem> {
    val terms = cleanCompatCacheSearchKeyword(query)
        .split(toshiakiCatalogCacheWhitespaceRegex)
        .filter(String::isNotBlank)
        .map(::ToshiakiCacheSearchTerm)
    val localResults = localHistory.asSequence()
        .filter { it.boardKey == boardKey }
        .filter { entry ->
            if (terms.isEmpty()) return@filter true
            val title = normalizeCompatSearchText(entry.title)
            val body = normalizedBodyTextByThreadId[entry.threadNo].orEmpty()
            terms.any { term ->
                title.contains(term.normalized) ||
                    entry.threadNo.contains(term.raw) ||
                    body.contains(term.normalized)
            }
        }
        .map { entry ->
            CatalogItem(
                id = entry.threadNo,
                threadUrl = entry.originalUrl,
                title = entry.title,
                thumbnailUrl = entry.thumbnailUrl,
                fullImageUrl = entry.thumbnailUrl,
                replyCount = entry.replyCount
            )
        }
    return (remoteResults.asSequence() + localResults)
        .distinctBy(CatalogItem::id)
        .toList()
}

/** The terms of an already cleaned query ([cleanCompatCacheSearchKeyword]), each normalized once. */
internal fun toshiakiCacheSearchTerms(query: String): List<ToshiakiCacheSearchTerm> =
    cleanCompatCacheSearchKeyword(query)
        .split(toshiakiCatalogCacheWhitespaceRegex)
        .filter(String::isNotBlank)
        .map(::ToshiakiCacheSearchTerm)

/**
 * Per locally cached thread (by thread number), the indexes of the search terms its search-normalized
 * body contains. Threads containing none are omitted. This is all the search needs from a body, so
 * the bodies themselves are dropped as soon as each thread has been scanned.
 */
internal typealias ToshiakiCacheBodyTermMatches = Map<String, Set<Int>>

/** Whether the cached body of [threadNo] contains term [index]; an absent body behaves as the empty text. */
private fun ToshiakiCacheBodyTermMatches.bodyContains(
    threadNo: String,
    index: Int,
    term: ToshiakiCacheSearchTerm
): Boolean = this[threadNo]?.contains(index) ?: term.normalized.isEmpty()

internal fun toshiakiCacheSearchTermMatchIndices(
    snapshot: ClassicThreadSnapshot,
    terms: List<ToshiakiCacheSearchTerm>
): Set<Int> {
    if (terms.isEmpty()) return emptySet()
    val body = normalizeCompatSearchText(toshiakiCacheSearchBodyText(snapshot))
    return terms.indices.filterTo(HashSet()) { body.contains(terms[it].normalized) }
}

/** [mergeCompatCacheSearchResultsNormalized] driven by [bodyTermMatches] instead of the bodies. */
internal fun mergeCompatCacheSearchResultsByTermMatches(
    remoteResults: List<CatalogItem>,
    localHistory: List<ClassicHistoryEntry>,
    boardKey: String,
    terms: List<ToshiakiCacheSearchTerm>,
    bodyTermMatches: ToshiakiCacheBodyTermMatches
): List<CatalogItem> {
    val localResults = localHistory.asSequence()
        .filter { it.boardKey == boardKey }
        .filter { entry ->
            if (terms.isEmpty()) return@filter true
            val title = normalizeCompatSearchText(entry.title)
            terms.withIndex().any { (index, term) ->
                title.contains(term.normalized) ||
                    entry.threadNo.contains(term.raw) ||
                    bodyTermMatches.bodyContains(entry.threadNo, index, term)
            }
        }
        .map { entry ->
            CatalogItem(
                id = entry.threadNo,
                threadUrl = entry.originalUrl,
                title = entry.title,
                thumbnailUrl = entry.thumbnailUrl,
                fullImageUrl = entry.thumbnailUrl,
                replyCount = entry.replyCount
            )
        }
    return (remoteResults.asSequence() + localResults)
        .distinctBy(CatalogItem::id)
        .toList()
}

/** [filterLegacyCompatCatalogCacheNormalized] driven by [bodyTermMatches] instead of the bodies. */
internal fun filterLegacyCompatCatalogCacheByTermMatches(
    items: List<CatalogItem>,
    terms: List<ToshiakiCacheSearchTerm>,
    mode: ToshiakiCatalogCacheSearchMode,
    bodyTermMatches: ToshiakiCacheBodyTermMatches
): List<CatalogItem> {
    if (terms.isEmpty()) return items
    return items.filter { item ->
        val title = normalizeCompatSearchText(item.title.orEmpty())
        fun matches(index: Int): Boolean {
            val term = terms[index]
            return title.contains(term.normalized) ||
                item.id.contains(term.raw) ||
                bodyTermMatches.bodyContains(item.id, index, term)
        }
        if (mode == ToshiakiCatalogCacheSearchMode.AND) terms.indices.all(::matches)
        else terms.indices.any(::matches)
    }
}

/** The whole cache search (every archive term and the old server) ends within this time. */
internal const val TOSHIAKI_CACHE_SEARCH_TOTAL_TIMEOUT_MILLIS = 60_000L

internal class ToshiakiCacheSearchTimeoutException : Exception("検索に時間がかかりすぎたため中止しました")
private val toshiakiCacheSearchArchiveJson = Json { ignoreUnknownKeys = true }

/**
 * The cache search's remote results. The reference app's own server (futabaapp.xsrv.jp) answered 403
 * for the whole site when checked on 2026-11-08, so the archive search the thread menu uses (inqueuet, then ふたポ
 * and ふたばフォレスト) comes first, one search per term within the shared deadline so OR and AND are filtered
 * locally as before. The old server is still tried last and quietly, in case it comes back; its
 * failure is never what the screen shows.
 */
internal suspend fun searchCompatCatalogCacheRemote(
    httpClient: FutachaHttp,
    boardUrl: String,
    query: String,
    searchArchive: (suspend (String, ArchiveSearchScope) -> List<ArchiveSearchItem>)? = null,
    searchLegacy: suspend () -> Result<List<CatalogItem>> = {
        searchLegacyCompatCatalogCache(httpClient, boardUrl, query)
    },
    totalTimeoutMillis: Long = TOSHIAKI_CACHE_SEARCH_TOTAL_TIMEOUT_MILLIS,
    onRemoteTermMatch: (String, String) -> Unit = { _, _ -> },
    onRemoteFailure: (Throwable) -> Unit = {}
): Result<List<CatalogItem>> = com.valoser.futacha.shared.util.resultCatching {
    // The Futaba cache and archive services never see an あいもげ board (AM-B4): its scope sends each term to
    // あいもげ's own archive (`/archive/{slug}?q=`), and the legacy cache server is not asked.
    val aimoge = com.valoser.futacha.shared.site.aimogeBoardShapeOf(boardUrl) != null
    val started = TimeSource.Monotonic.markNow()
    fun remaining(): Long = totalTimeoutMillis - started.elapsedNow().inWholeMilliseconds
    val scope = (if (aimoge) com.valoser.futacha.shared.network.extractPastSearchScope(boardUrl) else extractArchiveSearchScope(boardUrl))
        ?: if (aimoge) return Result.success(emptyList()) else return withTimeoutOrNull(totalTimeoutMillis) { searchLegacy() }
            ?: Result.failure(ToshiakiCacheSearchTimeoutException())
    suspend fun fetch(term: String): List<ArchiveSearchItem> = searchArchive?.invoke(term, scope)
        ?: searchInqueuetArchiveThreads(httpClient, toshiakiCacheSearchArchiveJson, term, scope,
            onSourceFailure = { onRemoteFailure(IllegalStateException(it)) })

    val allTerms = toshiakiCacheSearchTerms(query).map(ToshiakiCacheSearchTerm::raw).distinct()
        .ifEmpty { listOf(query.trim()) }
    if (aimoge) {
        val matches = searchCompatAimogeTerms(allTerms, totalTimeoutMillis) { fetch(it) }
        if (matches.rows.isEmpty()) matches.failure?.let { return Result.failure(it) }
        matches.failure?.let(onRemoteFailure)
        return Result.success(matches.rows.mapNotNull { item ->
            val url = buildCompatArchiveSourceThreadUrl(item) ?: return@mapNotNull null
            matches.termsByThread[item.threadId].orEmpty().forEach { onRemoteTermMatch(item.threadId, it) }
            CatalogItem(id = item.threadId, threadUrl = url, title = item.title, thumbnailUrl = item.thumbUrl,
                fullImageUrl = item.thumbUrl, replyCount = item.replyCount)
        })
    }
    var archiveFailure: Throwable? = null
    val archived = ArrayList<CatalogItem>()
    for (term in allTerms) {
        // The whole search shares one time limit: a slow archive ends the remaining terms.
        val left = remaining()
        if (left <= 0) {
            if (archiveFailure == null) archiveFailure = ToshiakiCacheSearchTimeoutException()
            break
        }
        val found = withTimeoutOrNull(left) {
            runSuspendCatchingPreservingCancellation { fetch(term) }
        } ?: Result.failure(ToshiakiCacheSearchTimeoutException())
        found.exceptionOrNull()?.let { if (archiveFailure == null) archiveFailure = it }
        found.getOrNull().orEmpty().forEach { item ->
            val url = buildCompatArchiveSourceThreadUrl(item) ?: return@forEach
            onRemoteTermMatch(item.threadId, term)
            archived += CatalogItem(
                id = item.threadId,
                threadUrl = url,
                title = item.title,
                thumbnailUrl = item.thumbUrl,
                fullImageUrl = item.thumbUrl,
                replyCount = item.replyCount
            )
        }
    }
    if (archived.isNotEmpty()) {
        archiveFailure?.let(onRemoteFailure)
        return Result.success(archived.distinctBy(CatalogItem::threadUrl))
    }
    val legacy = remaining().takeIf { it > 0 }
        ?.let { left -> withTimeoutOrNull(left) { searchLegacy() } }
        ?.getOrNull().orEmpty()
    if (legacy.isNotEmpty()) return Result.success(legacy)
    return archiveFailure?.let { Result.failure(it) } ?: Result.success(emptyList())
}

internal suspend fun searchLegacyCompatCatalogCache(
    httpClient: FutachaHttp,
    boardUrl: String,
    query: String
): Result<List<CatalogItem>> = runSuspendCatchingPreservingCancellation {
    withTimeoutOrNull(30_000L) {
        val board = Url(boardUrl.trim())
        val boardParameter = buildString {
            // The reference app deliberately sends the board parameter as HTTP,
            // even when the board was opened through HTTPS.
            append("http://").append(board.host)
            if (board.port != board.protocol.defaultPort) append(":").append(board.port)
            append(board.encodedPath.trimEnd('/')).append('/')
        }
        // Streamed so the bounded reader applies before the body is buffered.
        val body = httpClient.get(
            urlWithQuery(
                LEGACY_COMPAT_CATALOG_CACHE_SEARCH_URL,
                "server" to boardParameter,
                "keyword" to query,
                "device" to LEGACY_COMPAT_CACHE_USER_AGENT,
            ),
            listOf(HttpHeaders.UserAgent to LEGACY_COMPAT_CACHE_USER_AGENT),
        ) { response ->
            val text = readBoundedHttpResponseText(response, TOSHIAKI_CACHE_SEARCH_RESPONSE_MAX_BYTES)
            check(response.isSuccess) { "HTTP ${response.status}" }
            text
        }
        withContext(AppDispatchers.parsing) {
            val root = Json.parseToJsonElement(body).jsonObject
            root.stringValue("E")?.takeIf { it.isNotBlank() }?.let { error(it) }
            root["l"]?.jsonArray.orEmpty().mapNotNull { element ->
                val item = element.jsonObject
                val url = item.stringValue("u")?.replace("http://", "https://") ?: return@mapNotNull null
                val id = toshiakiCatalogCacheThreadIdRegex.find(url)?.groupValues?.getOrNull(1)
                    ?: item.stringValue("i")?.filter(Char::isDigit)?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                // The legacy API calls this field `c` (catalog thumbnail).  `b` is
                // not present in the sample reference app's response schema and would make a
                // perfectly valid cache result look image-less.
                val thumb = item.stringValue("c")?.replace("http://", "https://")
                CatalogItem(
                    id = id,
                    threadUrl = url,
                    title = item.stringValue("t"),
                    thumbnailUrl = thumb,
                    fullImageUrl = thumb,
                    thumbnailWidth = item.stringValue("e")?.toIntOrNull(),
                    thumbnailHeight = item.stringValue("f")?.toIntOrNull(),
                    replyCount = item.stringValue("C")?.toIntOrNull() ?: 0
                )
            }.distinctBy(CatalogItem::threadUrl)
        }
    } ?: error("過去スレ検索がタイムアウトしました")
}

internal fun filterLegacyCompatCatalogCache(
    items: List<CatalogItem>,
    query: String,
    mode: ToshiakiCatalogCacheSearchMode,
    supplementalTextById: Map<String, String> = emptyMap()
): List<CatalogItem> = filterLegacyCompatCatalogCacheNormalized(
    items = items,
    query = query,
    mode = mode,
    normalizedSupplementalTextById = supplementalTextById.mapValues { normalizeCompatSearchText(it.value) }
)

/**
 * [filterLegacyCompatCatalogCache] for supplemental text that is already
 * search-normalized; each title and term is also normalized only once.
 */
internal fun filterLegacyCompatCatalogCacheNormalized(
    items: List<CatalogItem>,
    query: String,
    mode: ToshiakiCatalogCacheSearchMode,
    normalizedSupplementalTextById: Map<String, String>
): List<CatalogItem> {
    val terms = query.trim().split(toshiakiCatalogCacheWhitespaceRegex)
        .filter(String::isNotBlank)
        .map(::ToshiakiCacheSearchTerm)
    if (terms.isEmpty()) return items
    return items.filter { item ->
        val title = normalizeCompatSearchText(item.title.orEmpty())
        val supplemental = normalizedSupplementalTextById[item.id].orEmpty()
        fun matches(term: ToshiakiCacheSearchTerm): Boolean =
            title.contains(term.normalized) ||
                item.id.contains(term.raw) ||
                supplemental.contains(term.normalized)
        if (mode == ToshiakiCatalogCacheSearchMode.AND) terms.all(::matches)
        else terms.any(::matches)
    }
}

internal fun toshiakiCacheSearchBodyText(snapshot: ClassicThreadSnapshot): String =
    snapshot.posts.joinToString("\n") { post ->
        listOfNotNull(post.subject, post.author, post.messageHtml).joinToString(" ")
    }

/**
 * Scans the locally cached threads of [boardKey] for [terms], one thread at a time per worker.
 * Only the term flags are kept: a decoded snapshot is dropped as soon as it has been scanned, so
 * memory stays at a couple of threads instead of every history body, and each store read lets
 * other store users in between. Cancelling the search stops after the thread being scanned.
 */
private suspend fun loadCompatCacheSearchBodyTermMatches(
    store: ClassicStore,
    localHistory: List<ClassicHistoryEntry>,
    boardKey: String,
    terms: List<ToshiakiCacheSearchTerm>
): ToshiakiCacheBodyTermMatches = coroutineScope {
    if (terms.isEmpty()) return@coroutineScope emptyMap()
    val semaphore = Semaphore(2)
    localHistory.asSequence()
        .filter { it.boardKey == boardKey }
        .distinctBy(ClassicHistoryEntry::canonicalUrl)
        .map { entry ->
            async {
                // The permit covers the scan too, so at most two decoded snapshots are alive.
                val matched = semaphore.withPermit {
                    val snapshot = runSuspendCatchingPreservingCancellation {
                        store.loadThreadSnapshotByCanonicalUrl(entry.canonicalUrl)
                    }.getOrNull()
                    val scanned = snapshot?.let {
                        withContext(AppDispatchers.parsing) { toshiakiCacheSearchTermMatchIndices(it, terms) }
                    }
                    yield()
                    scanned
                }
                entry.threadNo to matched
            }
        }
        .toList()
        .awaitAll()
        .mapNotNull { (threadNo, matched) -> matched?.takeIf { it.isNotEmpty() }?.let { threadNo to it } }
        .toMap()
}

private fun JsonObject.stringValue(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

/** Exact normalization used by CatalogCacheSearchKeywordHistory in the reference app. */
internal fun cleanCompatCacheSearchKeyword(keyword: String?): String =
    keyword.orEmpty()
        .replace('\u3000', ' ')
        .replace('\r', ' ')
        .replace('\n', ' ')
        .trim()

internal fun normalizeCompatCacheSearchHistory(stored: String): List<String> = buildList {
    stored.split('\n').forEach { raw ->
        val value = cleanCompatCacheSearchKeyword(raw)
        if (value.isNotBlank() && value !in this && size < TOSHIAKI_CACHE_SEARCH_HISTORY_MAX_STORED) {
            add(value)
        }
    }
}

/** Newest first, de-duplicated, and capped at the same 50 entries as the reference app. */
internal fun rememberCompatCacheSearchKeyword(stored: List<String>, keyword: String?): List<String> {
    val value = cleanCompatCacheSearchKeyword(keyword)
    if (value.isBlank()) return stored.distinct().take(TOSHIAKI_CACHE_SEARCH_HISTORY_MAX_STORED)
    return buildList {
        add(value)
        stored.forEach { old ->
            val normalized = cleanCompatCacheSearchKeyword(old)
            if (normalized.isNotBlank() && normalized != value && normalized !in this && size < TOSHIAKI_CACHE_SEARCH_HISTORY_MAX_STORED) {
                add(normalized)
            }
        }
    }
}

internal fun toshiakiCacheSearchSuggestions(stored: List<String>, query: String?): List<String> {
    val normalizedQuery = cleanCompatCacheSearchKeyword(query).lowercase()
    return stored.asSequence()
        .map(::cleanCompatCacheSearchKeyword)
        .filter(String::isNotBlank)
        .distinct()
        .filter { normalizedQuery.isBlank() || it.lowercase().contains(normalizedQuery) }
        .take(TOSHIAKI_CACHE_SEARCH_HISTORY_MAX_SUGGESTIONS)
        .toList()
}
