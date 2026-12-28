package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.site.largeThumbnailUrl
import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.parser.HtmlEntityDecoder
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.RetryOwner
import com.valoser.futacha.shared.network.http.urlWithQuery
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

private const val FUTAPO_SEARCH_URL = "https://kako.futakuro.com/futapo_parse_test.php"
private const val FUTABA_FOREST_BASE_URL = "https://futabaforest.net"
private const val THIRD_PARTY_SEARCH_REQUEST_TIMEOUT_MILLIS = 12_000L
private const val THIRD_PARTY_SEARCH_RESPONSE_MAX_BYTES = 2 * 1024 * 1024
private const val THIRD_PARTY_TITLE_MAX_CHARS = 512

// Futapo's own past-log screen asks this endpoint (kako.futakuro.com is its past-log database). Only the
// boards seen to answer are listed; any other board goes on to ふたばフォレスト or ends with no result.
private val FUTAPO_SEARCH_BOARDS = setOf("may/b", "img/b")
private val FUTABA_FOREST_SEARCH_BOARDS = setOf("may/b")

private val THIRD_PARTY_THREAD_ID_REGEX = Regex("""/res/(\p{Nd}{1,20})\.html?""")
private val FOREST_ITEM_REGEX = Regex(
    """<a[${REGEX_SPACE}]+href=['"]([^'"]*?/res/\p{Nd}{1,20}\.html?)['"][^>]*>(.*?)</a>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)
private val FOREST_THUMB_REGEX = Regex("""<img(?![A-Za-z0-9_])[^>]*(?<![A-Za-z0-9_])src=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
private val FOREST_TITLE_REGEX = Regex("""<small>(.*?)</small>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val FOREST_REPLY_REGEX = Regex("""<font(?![A-Za-z0-9_])[^>]*>[${REGEX_SPACE}]*(\p{Nd}{1,9})[${REGEX_SPACE}]*</font>""", RegexOption.IGNORE_CASE)
private val HTML_TAG_REGEX = Regex("<[^>]+>")

/**
 * Past-log search on sites other than inqueuet, for when inqueuet has no hit (it keeps only threads with
 * 100 replies or more). Tries ふたポ and then ふたばフォレスト; the first one that has results answers.
 * A failed source contributes no items but is reported separately from a successful empty search.
 *
 * The result's [ArchiveSearchItem.htmlUrl] is the thread's own board URL, so opening it shows the live
 * thread or, once it has fallen, the same external-archive fallback every fallen thread gets.
 */
internal suspend fun searchThirdPartyArchiveThreads(
    httpClient: FutachaHttp,
    query: String,
    scope: ArchiveSearchScope?,
    limit: Int,
    includeAllSources: Boolean = false,
    onSourceFailure: (String) -> Unit = {}
): List<ArchiveSearchItem> {
    val normalized = query.trim()
    if (normalized.isEmpty() || scope == null) return emptyList()
    val boardKey = "${scope.server.lowercase()}/${scope.board.lowercase()}"
    val safeLimit = limit.coerceIn(1, 100)
    val combined = mutableListOf<ArchiveSearchItem>()
    if (boardKey in FUTAPO_SEARCH_BOARDS) {
        val items = runThirdPartySearch("ふたポ", onSourceFailure) { searchFutapo(httpClient, normalized, scope, safeLimit) }
        if (!includeAllSources && items.isNotEmpty()) return items
        combined += items
    }
    if (boardKey in FUTABA_FOREST_SEARCH_BOARDS) {
        val items = runThirdPartySearch("ふたばフォレスト", onSourceFailure) { searchFutabaForest(httpClient, normalized, scope, safeLimit) }
        if (!includeAllSources && items.isNotEmpty()) return items
        combined += items
    }
    return combined.distinctBy { "${it.server}/${it.board}/${it.threadId}" }.take(if (includeAllSources) 100 else safeLimit)
}

private suspend fun runThirdPartySearch(source: String, onFailure: (String) -> Unit, block: suspend () -> List<ArchiveSearchItem>): List<ArchiveSearchItem> =
    try {
        block()
    } catch (e: CancellationException) {
        // Only the caller's own cancellation ends the search; a timeout inside is just a site that did not answer.
        currentCoroutineContext().ensureActive()
        onFailure("$source：検索がタイムアウトしました")
        emptyList()
    } catch (_: Throwable) {
        onFailure("$source：検索結果を取得できませんでした")
        emptyList()
    }

private suspend fun fetchThirdPartyText(
    httpClient: FutachaHttp,
    url: String,
    vararg parameters: Pair<String, Any?>
): String = withSilenceLimitOrNull(THIRD_PARTY_SEARCH_REQUEST_TIMEOUT_MILLIS) {
    httpClient.execute(HttpRequestSpec(
        HttpMethodName.GET,
        urlWithQuery(url, *parameters),
        // A site that does not answer must not hold the search for the client's own retries.
        retry = RetryOwner.Caller,
    )) { response ->
        check(response.status in 200..299) { "HTTP ${response.status}" }
        readBoundedHttpResponseText(response, BodyStatuses.SuccessOnly, THIRD_PARTY_SEARCH_RESPONSE_MAX_BYTES)
    }
} ?: throw IllegalStateException("検索がタイムアウトしました")

private suspend fun searchFutapo(
    httpClient: FutachaHttp,
    query: String,
    scope: ArchiveSearchScope,
    limit: Int
): List<ArchiveSearchItem> {
    val body = fetchThirdPartyText(
        httpClient, FUTAPO_SEARCH_URL,
        "s" to "${scope.server.lowercase()}_${scope.board.lowercase()}",
        "k" to query,
        "li" to limit,
        "sm" to 0,
        "so" to 1,
        "as" to 0,
        "st" to 0,
    )
    return withContext(AppDispatchers.parsing) { parseFutapoSearchResponse(body, scope, limit) }
}

/**
 * One result per line, fields separated by `<>`: thread URL, thumbnail URL, reply count, then (index 7)
 * the title, whose `>` quote marks arrive HTML-escaped.
 */
internal fun parseFutapoSearchResponse(body: String, scope: ArchiveSearchScope, limit: Int): List<ArchiveSearchItem> {
    val items = ArrayList<ArchiveSearchItem>()
    for (line in body.lineSequence()) {
        if (items.size >= limit) break
        val fields = line.split("<>")
        if (fields.size < 8) continue
        val threadId = THIRD_PARTY_THREAD_ID_REGEX.find(fields[0])?.groupValues?.getOrNull(1) ?: continue
        val thumb = fields[1].trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?.let { if (it.startsWith("http://kako.futakuro.com/")) "https://" + it.removePrefix("http://") else it }
        items += ArchiveSearchItem(
            threadId = threadId,
            server = scope.server,
            board = scope.board,
            title = HtmlEntityDecoder.decode(fields[7]).trim().cutText(THIRD_PARTY_TITLE_MAX_CHARS).ifBlank { null },
            htmlUrl = "https://${scope.server}.2chan.net/${scope.board}/res/$threadId.htm",
            thumbUrl = thumb,
            replyCount = fields[2].trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
        )
    }
    return items.distinctBy { it.threadId }
}

private suspend fun searchFutabaForest(
    httpClient: FutachaHttp,
    query: String,
    scope: ArchiveSearchScope,
    limit: Int
): List<ArchiveSearchItem> {
    val body = fetchThirdPartyText(httpClient, "$FUTABA_FOREST_BASE_URL/index.htm", "sm" to 1, "words" to query)
    return withContext(AppDispatchers.parsing) { parseFutabaForestSearchResponse(body, scope, limit) }
}

/** The result page is a table of `<a href='b/res/ID.htm'>` cells holding a thumbnail, a short title and the reply count. */
internal fun parseFutabaForestSearchResponse(html: String, scope: ArchiveSearchScope, limit: Int): List<ArchiveSearchItem> {
    val items = ArrayList<ArchiveSearchItem>()
    for (match in FOREST_ITEM_REGEX.eachMatch(html)) {
        if (items.size >= limit) break
        val href = match.groupValues[1]
        val threadId = THIRD_PARTY_THREAD_ID_REGEX.find(href)?.groupValues?.getOrNull(1) ?: continue
        val cell = match.groupValues[2]
        val title = FOREST_TITLE_REGEX.find(cell)?.groupValues?.getOrNull(1)
            ?.let { HtmlEntityDecoder.decode(it.replace(HTML_TAG_REGEX, "")).trim() }
            ?.cutText(THIRD_PARTY_TITLE_MAX_CHARS)?.ifBlank { null }
        val thumb = FOREST_THUMB_REGEX.find(cell)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let {
                when {
                    it.startsWith("http://") || it.startsWith("https://") -> it
                    it.startsWith("/") -> "$FUTABA_FOREST_BASE_URL$it"
                    else -> "$FUTABA_FOREST_BASE_URL/$it"
                }
            }
            // Its result page is a catalog, so it names the 50px pictures; the 250px ones are beside them.
            ?.let(::largeThumbnailUrl)
        items += ArchiveSearchItem(
            threadId = threadId,
            server = scope.server,
            board = scope.board,
            title = title,
            htmlUrl = "https://${scope.server}.2chan.net/${scope.board}/res/$threadId.htm",
            thumbUrl = thumb,
            replyCount = FOREST_REPLY_REGEX.find(cell)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        )
    }
    return items.distinctBy { it.threadId }
}
