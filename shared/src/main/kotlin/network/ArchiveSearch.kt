package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.RetryOwner
import com.valoser.futacha.shared.network.http.urlWithQuery
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * The board a past-log search runs on. [aimogeSlug] is set only by [extractPastSearchScope] for an あいもげ board:
 * the search then asks あいもげ's own archive and never the Futaba services ([server] is "aimoge").
 */
data class ArchiveSearchScope(val server: String, val board: String, val aimogeSlug: String? = null)

data class ArchiveSearchItem(
    val threadId: String,
    val server: String,
    val board: String,
    /** The thread's own title; null when the search does not tell it ([foundPost] is then what the row shows). */
    val title: String? = null,
    val htmlUrl: String,
    /** The thread's picture, or the one of [foundPost]: only [threadThumbUrl] goes on to the opened thread. */
    val thumbUrl: String? = null,
    val replyCount: Int = 0,
    val status: String? = null,
    val totalBytes: Long? = null,
    val savedAt: Long? = null,
    val createdAt: Long? = null,
    val finalizedAt: Long? = null,
    val uploadedAt: Long? = null,
    /** The reply the thread was found by, for the list of results only: never the title of the opened thread. */
    val foundPost: String? = null
) {
    /** What a row of the results shows: the thread's title, else the reply it was found by; blank when neither is known. */
    val shownLine: String get() = title?.takeIf(String::isNotBlank) ?: foundPost.orEmpty()

    /** The picture of the thread itself, null when [thumbUrl] is the found reply's. */
    val threadThumbUrl: String? get() = thumbUrl.takeIf { foundPost == null }
}

private const val FUTABA_HOST_SUFFIX = ".2chan.net"
private const val INQUEUET_HOST_SUFFIX = ".inqueuet.com"
private const val DEFAULT_ARCHIVE_SEARCH_SERVER = "may"
private const val DEFAULT_ARCHIVE_SEARCH_LIMIT = 20
private const val MAX_ARCHIVE_SEARCH_LIMIT = 100
private const val ARCHIVE_THUMBNAIL_HEAD_MAX_LINES = 80
private const val ARCHIVE_THUMBNAIL_HEAD_MAX_BYTES = 96 * 1024
private const val ARCHIVE_THUMBNAIL_READ_BUFFER_BYTES = 8 * 1024
private const val ARCHIVE_THUMBNAIL_MAX_ZERO_READ_RETRIES = 80
private const val ARCHIVE_THUMBNAIL_ZERO_READ_BACKOFF_MILLIS = 25L
private const val ARCHIVE_THUMBNAIL_RESPONSE_TIMEOUT_MILLIS = 10_000L
private const val ARCHIVE_SEARCH_PROBE_CONCURRENCY = 4
// The search request (including its body) and the availability probes each get
// a bounded share; without them a slow archive kept the search spinner up for
// minutes (the platform client retries a GET up to 3 x 75 s).
private const val ARCHIVE_SEARCH_REQUEST_TIMEOUT_MILLIS = 30_000L
private const val ARCHIVE_SEARCH_PROBE_PHASE_TIMEOUT_MILLIS = 20_000L
private const val ARCHIVE_SEARCH_RESPONSE_MAX_BYTES = 2 * 1024 * 1024
private const val ARCHIVE_SEARCH_QUERY_MAX_CHARS = 512
private const val ARCHIVE_RESULT_URL_MAX_CHARS = 8 * 1024
private const val ARCHIVE_RESULT_ID_MAX_CHARS = 256
private const val ARCHIVE_RESULT_TITLE_MAX_CHARS = 512
private const val ARCHIVE_RESULT_STATUS_MAX_CHARS = 64
private val ARCHIVE_THREAD_RES_ID_REGEX = Regex("""/res/([0-9]+)\.html?""")
private val ARCHIVE_THREAD_ID_REGEX = Regex("""[0-9]{1,20}""")
private val ARCHIVE_SERVER_REGEX = Regex("""[A-Za-z0-9-]{1,63}""")
private val ARCHIVE_BOARD_REGEX = Regex("""[A-Za-z0-9_-]{1,80}""")
private val ARCHIVE_THUMB_IMG_REGEX = Regex(
    """<img(?![A-Za-z0-9_])[^>]{0,700}(?<![A-Za-z0-9_])src[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['"]([^'"]*/thumb/[^'"]+)['"][^>]{0,700}>""",
    RegexOption.IGNORE_CASE
)

private data class ArchiveThreadProbe(
    val statusCode: Int?,
    val thumbnailUrl: String?
)

@Serializable
private data class InqueuetArchiveSearchResponse(
    val q: String? = null,
    val server: String? = null,
    val board: String? = null,
    val limit: Int? = null,
    val count: Int? = null,
    val results: List<InqueuetArchiveSearchResult> = emptyList()
)

@Serializable
private data class InqueuetArchiveSearchResult(
    val id: String? = null,
    val server: String? = null,
    val board: String? = null,
    @SerialName("thread_no")
    val threadNo: String? = null,
    val threadId: String? = null,
    @SerialName("reply_count")
    val replyCount: Int? = null,
    @SerialName("replyCount")
    val replyCountLegacy: Int? = null,
    val status: String? = null,
    @SerialName("total_bytes")
    val totalBytes: Long? = null,
    @SerialName("saved_at")
    val savedAt: Long? = null,
    val title: String? = null,
    @SerialName("archive_url")
    val archiveUrl: String? = null,
    val htmlUrl: String? = null,
    val thumbUrl: String? = null,
    @SerialName("thumb_url")
    val thumbUrlSnake: String? = null,
    val thumbnailUrl: String? = null,
    @SerialName("thumbnail_url")
    val thumbnailUrlSnake: String? = null
)

/**
 * The scope of the past-log search screens: [extractArchiveSearchScope], or for an あいもげ board a scope that sends
 * the search to あいもげ's archive (`/archive/{slug}?q=`). The thread fallbacks keep using [extractArchiveSearchScope],
 * which stays null for あいもげ; ふたボード has no past log the app can search, so both are null for it.
 */
fun extractPastSearchScope(boardUrl: String?): ArchiveSearchScope? {
    if (boardUrl.isNullOrBlank()) return null
    com.valoser.futacha.shared.site.aimogeBoardShapeOf(boardUrl)?.let { board ->
        if (!com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled) return null
        val slug = board.trimEnd('/').substringAfterLast('/')
        return ArchiveSearchScope(server = "aimoge", board = slug, aimogeSlug = slug)
    }
    return extractArchiveSearchScope(boardUrl)
}

fun extractPastSearchScope(board: BoardSummary?): ArchiveSearchScope? = extractPastSearchScope(board?.url)

fun extractArchiveSearchScope(board: BoardSummary?): ArchiveSearchScope? {
    return extractArchiveSearchScope(board?.url)
}

fun extractArchiveSearchScope(boardUrl: String?): ArchiveSearchScope? {
    if (boardUrl.isNullOrBlank()) return null
    // Another site's boards are never sent to the Futaba archive search services.
    if (com.valoser.futacha.shared.site.isOfAnotherSiteThanFutaba(boardUrl)) return null
    return runCatching {
        if (!boardUrl.contains("://")) return null
        val normalizedUrl = resolveBaseUrlFromThreadUrl(boardUrl) ?: boardUrl
        val baseUrl = BoardUrlResolver.resolveBoardBaseUrl(normalizedUrl)
        val parsed = Url(baseUrl)
        if (parsed.host.isBlank()) return null
        val server = parsed.host.substringBefore('.', parsed.host).ifBlank { return null }
        val boardSlug = BoardUrlResolver.resolveBoardSlug(normalizedUrl).ifBlank { return null }
        ArchiveSearchScope(server = server, board = boardSlug)
    }.getOrNull()
}

fun buildInqueuetArchiveUrl(sourceUrl: String): String? {
    if (sourceUrl.isBlank() || !sourceUrl.contains("://")) return null
    return runCatching {
        val url = Url(sourceUrl.trim())
        if (url.protocol.name !in setOf("http", "https")) return null
        val server = resolveInqueuetArchiveServer(url.host) ?: return null
        val encodedPath = url.encodedPath.takeIf { it.isNotBlank() } ?: return null
        "https://$server.inqueuet.com$encodedPath"
    }.getOrNull()
}

fun buildInqueuetArchiveThreadUrlFromUrl(sourceUrl: String): String? {
    val archiveUrl = buildInqueuetArchiveUrl(sourceUrl) ?: return null
    return if (ARCHIVE_THREAD_RES_ID_REGEX.containsMatchIn(archiveUrl)) archiveUrl else null
}

fun isInqueuetArchiveUrl(url: String): Boolean {
    if (url.isBlank() || !url.contains("://")) return false
    return runCatching {
        val parsed = Url(url.trim())
        if (parsed.protocol.name !in setOf("http", "https")) return false
        val host = parsed.host.trim().lowercase().trim('.')
        host == "inqueuet.com" || host.endsWith(INQUEUET_HOST_SUFFIX)
    }.getOrDefault(false)
}

fun buildInqueuetArchiveThreadUrl(
    boardUrl: String,
    threadId: String
): String? {
    val sourceThreadUrl = runCatching {
        BoardUrlResolver.resolveThreadUrl(boardUrl, threadId)
    }.getOrNull() ?: return null
    return buildInqueuetArchiveUrl(sourceThreadUrl)
}

/** The thread number the person typed, in ASCII digits; null when the words are not one. */
private fun asciiThreadNumberOf(words: String): String? {
    if (words.length > 20 || words.any { Character.digit(it, 10) < 0 }) return null
    return words.map { '0' + Character.digit(it, 10) }.joinToString("").takeIf(ARCHIVE_THREAD_ID_REGEX::matches)
}

/** The thread a typed number may be, not looked at yet: it can as well be a title of digits (「2024」). */
fun buildDirectArchiveSearchItems(
    query: String,
    scope: ArchiveSearchScope?,
    archiveBaseUrl: String? = null
): List<ArchiveSearchItem> {
    val normalized = query.trim()
    if (normalized.isBlank()) return emptyList()
    // Typed with a Japanese keyboard (１２３) it is the same number; an address holds the ASCII digits.
    val number = asciiThreadNumberOf(normalized) ?: return emptyList()
    val board = scope?.board ?: return emptyList()
    val base = archiveBaseUrl?.trim()?.trimEnd('/')
        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
       ?: ("https://" + scope.server + ".inqueuet.com")
    val scopedThreadUrl = "$base/$board/res/$number.htm"
    return listOf(
        ArchiveSearchItem(
            threadId = number,
            server = scope.server,
            board = scope.board,
            title = "No.$number",
            htmlUrl = scopedThreadUrl
        )
    )
}

/**
 * Past-log search: inqueuet first. When it has no hit (it keeps only threads with 100 replies or more) or
 * fails, ふたポ and ふたばフォレスト are asked for the same words, and their threads are returned the same
 * way (no mark says which site found them). A failure of inqueuet is only reported when the
 * other sites have nothing either. Words that are a number are looked up as a thread's number first; when inqueuet
 * has no such thread they are searched as words like any other (a title can be 「2024」), and the other places are asked
 * as the screen says: a number probe alone was told as "none found" for every place. A search against a custom
 * [archiveBaseUrl] stays with inqueuet alone.
 */
/** Which places a past-log search asks: the usual order (the others only when inqueuet has nothing) or all of them. */
enum class ArchiveSources { Usual, All }

/** Whether the board's past-log search can ask places other than its own archive (あいもげ asks only its own). */
fun ArchiveSearchScope?.offersOtherArchives(): Boolean = this?.aimogeSlug == null

/**
 * A past-log search's answer. "Nothing found" is said only when every place asked answered ([NoneFound]); when some
 * could not be asked and the rest found nothing, the search does not know ([Unknown]). Before, a search whose
 * inqueuet found nothing and whose other places all failed answered an empty list, shown as 「該当なし」.
 */
sealed interface ArchiveSearchAnswer {
    /** Threads found; [unanswered] names the places that could not be asked (more may exist there). */
    data class Found(val items: List<ArchiveSearchItem>, val unanswered: List<String>) : ArchiveSearchAnswer

    /** Every place asked answered, and none has the words. */
    data object NoneFound : ArchiveSearchAnswer

    /** Nothing found, but [unanswered] could not be asked. */
    data class Unknown(val unanswered: List<String>) : ArchiveSearchAnswer

    /** The search could not run (words refused, the whole search timed out before any place answered). */
    data class Failed(val error: Throwable) : ArchiveSearchAnswer
}

/**
 * The past-log search of every mode: [searchInqueuetArchiveThreads] with the places that failed gathered into the
 * answer. Returns its answer for every ending but the caller's own cancellation (a timeout inside is an answer).
 */
suspend fun searchPastThreads(
    httpClient: FutachaHttp,
    archiveSearchJson: Json,
    query: String,
    scope: ArchiveSearchScope?,
    sources: ArchiveSources,
    limit: Int = DEFAULT_ARCHIVE_SEARCH_LIMIT,
): ArchiveSearchAnswer {
    val unanswered = mutableListOf<String>()
    fun noneOr(error: Throwable): ArchiveSearchAnswer =
        if (unanswered.isEmpty()) ArchiveSearchAnswer.Failed(error) else ArchiveSearchAnswer.Unknown(unanswered.distinct())
    val items = try {
        searchInqueuetArchiveThreads(httpClient, archiveSearchJson, query, scope, limit,
            includeAllSources = sources == ArchiveSources.All, onSourceFailure = { unanswered += it })
    } catch (cancelled: CancellationException) {
        // Only leaving (the caller's own cancellation) goes on; a timeout inside is an answer.
        currentCoroutineContext().ensureActive()
        return noneOr(cancelled)
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
        // Any failure of the places' search (a refused word, a broken answer) is this search's answer, never thrown.
        return noneOr(failure)
    }
    val failed = unanswered.distinct()
    return when {
        items.isNotEmpty() -> ArchiveSearchAnswer.Found(items, failed)
        failed.isEmpty() -> ArchiveSearchAnswer.NoneFound
        else -> ArchiveSearchAnswer.Unknown(failed)
    }
}

/** Tests replace this to count the あいもげ archive searches without a network. */
internal var aimogeArchiveSearcher: suspend (String, String, Int, (String) -> Unit) -> List<ArchiveSearchItem> =
    { slug, query, limit, onFailure ->
        com.valoser.futacha.shared.network.aimoge.searchAimogeArchiveThreadsWithOwnClient(slug, query, limit, onSourceFailure = onFailure)
    }

/**
 * The places' search under [searchPastThreads], reporting each place that failed to [onSourceFailure]. Called directly
 * only by searches that ask word by word and report the failed places themselves (the toshiaki archive and cache
 * searches); `PastThreadSearchArchitectureTest` holds the list.
 */
internal suspend fun searchInqueuetArchiveThreads(
    httpClient: FutachaHttp,
    archiveSearchJson: Json,
    query: String,
    scope: ArchiveSearchScope?,
    limit: Int = DEFAULT_ARCHIVE_SEARCH_LIMIT,
    archiveBaseUrl: String? = null,
    includeAllSources: Boolean = false,
    onSourceFailure: (String) -> Unit = {}
): List<ArchiveSearchItem> {
    val normalized = query.trim()
    require(normalized.isNotBlank()) { "q required" }
    require(normalized.length <= ARCHIVE_SEARCH_QUERY_MAX_CHARS) {
        "q exceeds $ARCHIVE_SEARCH_QUERY_MAX_CHARS characters"
    }
    scope?.aimogeSlug?.let { slug ->
        // あいもげ: its own archive only; the Futaba services never see an あいもげ board.
        require(normalized.length <= com.valoser.futacha.shared.network.aimoge.AIMOGE_SEARCH_QUERY_MAX_CHARS) { "q exceeds ${com.valoser.futacha.shared.network.aimoge.AIMOGE_SEARCH_QUERY_MAX_CHARS} characters" }
        return aimogeArchiveSearcher(slug, normalized, limit, onSourceFailure)
    }
    if (archiveBaseUrl != null) {
        return searchInqueuetArchiveThreadsOnly(httpClient, archiveSearchJson, normalized, scope, limit, archiveBaseUrl)
    }
    var failure: Throwable? = null
    val primary = try {
        searchInqueuetArchiveThreadsOnly(httpClient, archiveSearchJson, normalized, scope, limit, archiveBaseUrl)
    } catch (e: CancellationException) {
        // A timeout inside the search surfaces as a cancellation too; only leaving the screen is rethrown.
        currentCoroutineContext().ensureActive()
        failure = e
        onSourceFailure("inqueuet：検索がタイムアウトしました")
        null
    } catch (e: Throwable) {
        failure = e
        onSourceFailure("inqueuet：検索結果を取得できませんでした")
        null
    }
    if (!includeAllSources && !primary.isNullOrEmpty()) return primary
    val others = searchThirdPartyArchiveThreads(httpClient, normalized, scope, limit, includeAllSources, onSourceFailure)
    if (includeAllSources && (!primary.isNullOrEmpty() || others.isNotEmpty())) {
        return (primary.orEmpty() + others).distinctBy { "${it.server.lowercase()}/${it.board.lowercase()}/${it.threadId}" }
            .take(MAX_ARCHIVE_SEARCH_LIMIT)
    }
    if (others.isNotEmpty()) return others
    failure?.let { throw it }
    return primary.orEmpty()
}

private suspend fun searchInqueuetArchiveThreadsOnly(
    httpClient: FutachaHttp,
    archiveSearchJson: Json,
    normalized: String,
    scope: ArchiveSearchScope?,
    limit: Int,
    archiveBaseUrl: String?
): List<ArchiveSearchItem> {
    val directItems = buildDirectArchiveSearchItems(normalized, scope, archiveBaseUrl)
    val threadOfThatNumber = enrichAvailableArchiveSearchItems(httpClient, directItems)
    if (threadOfThatNumber.isNotEmpty()) return threadOfThatNumber

    val safeLimit = limit.coerceIn(1, MAX_ARCHIVE_SEARCH_LIMIT)
    val hostServer = scope?.server
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: DEFAULT_ARCHIVE_SEARCH_SERVER
    val searchBase = archiveBaseUrl?.trim()?.trimEnd('/')
        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        ?: "https://$hostServer.inqueuet.com"
    val body = withSilenceLimitOrNull(ARCHIVE_SEARCH_REQUEST_TIMEOUT_MILLIS) {
        // Streamed: get() buffered the whole response before the bounded reader ran.
        // The platform's GET retries stay enabled (a stale keep-alive socket
        // recovers at once); the deadline above bounds them.
        httpClient.execute(HttpRequestSpec(HttpMethodName.GET, urlWithQuery(
            "$searchBase/search",
            "q" to normalized,
            "server" to scope?.server?.trim()?.takeIf { it.isNotBlank() },
            "board" to scope?.board?.trim()?.takeIf { it.isNotBlank() },
            "limit" to safeLimit,
        ))) { response ->
            val text = readBoundedHttpResponseText(response, BodyStatuses.AnyStatus("a failure is told with the start of its body"), ARCHIVE_SEARCH_RESPONSE_MAX_BYTES)
            if (response.status !in 200..299) {
                val detail = if (text.isBlank()) "" else ": ${text.cutText(120)}"
                throw NetworkException(
                    "過去ログ検索に失敗しました (HTTP ${response.status}$detail)",
                    response.status
                )
            }
            text
        }
    } ?: throw NetworkException("過去ログ検索がタイムアウトしました")

    val decoded = withContext(AppDispatchers.parsing) {
        archiveSearchJson.decodeFromString<InqueuetArchiveSearchResponse>(body)
    }
    // The remote endpoint is not trusted to honor the requested limit. Bound
    // the decoded collection before launching availability probes so a large
    // response cannot create thousands of suspended coroutines at once.
    val items = decoded.results.asSequence()
        .take(safeLimit)
        .mapNotNull { result -> result.toArchiveSearchItem(scope, searchBase) }
        .toList()
    return enrichAvailableArchiveSearchItems(httpClient, items)
}

private fun resolveInqueuetArchiveServer(host: String): String? {
    val normalizedHost = host.trim().lowercase().trim('.')
    val server = when {
        normalizedHost.endsWith(FUTABA_HOST_SUFFIX) ->
            normalizedHost.removeSuffix(FUTABA_HOST_SUFFIX)
        normalizedHost.endsWith(INQUEUET_HOST_SUFFIX) ->
            normalizedHost.removeSuffix(INQUEUET_HOST_SUFFIX)
        else -> null
    }?.takeIf { it.isNotBlank() && !it.contains('.') }
    return server
}

private fun resolveBaseUrlFromThreadUrl(threadUrl: String): String? {
    return runCatching {
        val url = Url(threadUrl)
        val segments = url.encodedPath.split('/').filter { it.isNotBlank() }
        val boardSegments = segments.takeWhile { it.lowercase() != "res" }
        if (boardSegments.isEmpty()) return null
        val path = "/" + boardSegments.joinToString("/")
        buildString {
            append(url.protocol.name)
            append("://")
            append(url.host)
            if (url.port != url.protocol.defaultPort) {
                append(":${url.port}")
            }
            append(path.trimEnd('/'))
        }
    }.getOrNull()
}

private fun InqueuetArchiveSearchResult.toArchiveSearchItem(
    fallbackScope: ArchiveSearchScope?,
    archiveBaseUrl: String
): ArchiveSearchItem? {
    val boundedIdParts = id
        ?.takeIf { it.length <= ARCHIVE_RESULT_ID_MAX_CHARS }
        ?.split('/')
    val resolvedThreadId = sequenceOf(
        threadNo,
        threadId,
        boundedIdParts?.getOrNull(2),
        archiveUrl?.takeIf { it.length <= ARCHIVE_RESULT_URL_MAX_CHARS }
            ?.let { ARCHIVE_THREAD_RES_ID_REGEX.find(it)?.groupValues?.getOrNull(1) },
        htmlUrl?.takeIf { it.length <= ARCHIVE_RESULT_URL_MAX_CHARS }
            ?.let { ARCHIVE_THREAD_RES_ID_REGEX.find(it)?.groupValues?.getOrNull(1) }
    ).mapNotNull { candidate ->
        candidate?.trim()?.takeIf(ARCHIVE_THREAD_ID_REGEX::matches)
    }.firstOrNull()
        ?: return null
    val resolvedServer = sequenceOf(server, boundedIdParts?.getOrNull(0), fallbackScope?.server)
        .mapNotNull { candidate -> candidate?.trim()?.takeIf(ARCHIVE_SERVER_REGEX::matches) }
        .firstOrNull()
        ?: return null
    val resolvedBoard = sequenceOf(board, boundedIdParts?.getOrNull(1), fallbackScope?.board)
        .mapNotNull { candidate -> candidate?.trim()?.takeIf(ARCHIVE_BOARD_REGEX::matches) }
        .firstOrNull()
        ?: return null
    val rawResolvedUrl = sequenceOf(archiveUrl, htmlUrl)
        .mapNotNull { candidate ->
            candidate
                ?.takeIf { it.length <= ARCHIVE_RESULT_URL_MAX_CHARS }
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        }
        .firstOrNull()
        ?: buildArchiveThreadUrlOrNull(resolvedServer, resolvedBoard, resolvedThreadId, archiveBaseUrl)
        ?: return null
    val resolvedUrl = normalizeArchivePageUrl(
        candidate = rawResolvedUrl,
        expectedThreadId = resolvedThreadId,
        archiveBaseUrl = archiveBaseUrl
    ) ?: return null
    val resolvedThumbUrl = listOf(thumbUrl, thumbUrlSnake, thumbnailUrl, thumbnailUrlSnake)
        .firstNotNullOfOrNull { candidate ->
            candidate
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        }
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.let { normalizeArchiveResourceUrl(it, resolvedUrl) }
    return ArchiveSearchItem(
        threadId = resolvedThreadId,
        server = resolvedServer,
        board = resolvedBoard,
        title = title?.cutText(ARCHIVE_RESULT_TITLE_MAX_CHARS),
        htmlUrl = resolvedUrl,
        thumbUrl = resolvedThumbUrl,
        replyCount = (replyCount ?: replyCountLegacy ?: 0).coerceAtLeast(0),
        status = status?.cutText(ARCHIVE_RESULT_STATUS_MAX_CHARS),
        totalBytes = totalBytes?.coerceAtLeast(0L),
        savedAt = savedAt,
        uploadedAt = savedAt
    )
}

private fun buildArchiveThreadUrlOrNull(
    server: String,
    board: String,
    threadId: String,
    archiveBaseUrl: String = "https://$server.inqueuet.com"
): String? {
    if (server.isBlank() || board.isBlank() || threadId.isBlank()) return null
    val base = archiveBaseUrl.trim().trimEnd('/')
        .takeIf { it.startsWith("http://") || it.startsWith("https://") }
        ?: "https://$server.inqueuet.com"
    return "$base/$board/res/$threadId.htm"
}

private fun normalizeArchivePageUrl(
    candidate: String,
    expectedThreadId: String,
    archiveBaseUrl: String
): String? {
    if (candidate.length > ARCHIVE_RESULT_URL_MAX_CHARS) return null
    return runCatching {
        val parsed = Url(candidate)
        if (parsed.protocol.name !in setOf("http", "https")) return null
        val host = parsed.host.trim().lowercase().trim('.')
        val baseHost = Url(archiveBaseUrl).host.trim().lowercase().trim('.')
        val isAllowedHost = host == baseHost ||
            host == "inqueuet.com" ||
            host.endsWith(INQUEUET_HOST_SUFFIX)
        if (!isAllowedHost) return null
        val urlThreadId = ARCHIVE_THREAD_RES_ID_REGEX
            .find(parsed.encodedPath)
            ?.groupValues
            ?.getOrNull(1)
        if (urlThreadId != expectedThreadId) return null
        parsed.toString()
    }.getOrNull()
}

private fun normalizeArchiveResourceUrl(
    resourceUrl: String,
    pageUrl: String
): String? {
    if (resourceUrl.length > ARCHIVE_RESULT_URL_MAX_CHARS) return null
    val absolute = when {
        resourceUrl.startsWith("http://") || resourceUrl.startsWith("https://") -> resourceUrl
        resourceUrl.startsWith("//") -> "https:$resourceUrl"
        else -> runCatching {
            val page = Url(pageUrl)
            val origin = buildString {
                append(page.protocol.name)
                append("://")
                append(page.host)
                if (page.port != page.protocol.defaultPort) {
                    append(":${page.port}")
                }
            }
            if (resourceUrl.startsWith("/")) {
                "$origin$resourceUrl"
            } else {
                val basePath = page.encodedPath.substringBeforeLast('/', "")
                "$origin$basePath/$resourceUrl"
            }
        }.getOrNull()
    } ?: return null
    return runCatching {
        val resource = Url(absolute)
        val page = Url(pageUrl)
        if (resource.protocol.name !in setOf("http", "https")) return null
        val host = resource.host.trim().lowercase().trim('.')
        val pageHost = page.host.trim().lowercase().trim('.')
        if (host != pageHost && host != "inqueuet.com" && !host.endsWith(INQUEUET_HOST_SUFFIX)) {
            return null
        }
        resource.toString()
    }.getOrNull()
}

private suspend fun enrichAvailableArchiveSearchItems(
    httpClient: FutachaHttp,
    items: List<ArchiveSearchItem>
): List<ArchiveSearchItem> = coroutineScope {
    val semaphore = Semaphore(ARCHIVE_SEARCH_PROBE_CONCURRENCY)
    val probeDeadline = TimeSource.Monotonic.markNow() + ARCHIVE_SEARCH_PROBE_PHASE_TIMEOUT_MILLIS.milliseconds
    items.map { item ->
        async {
            // A probe that does not finish within the shared deadline keeps the
            // item (unknown availability, no extra thumbnail) instead of holding
            // the whole result list back.
            val probe = withTimeoutOrNull(-probeDeadline.elapsedNow()) {
                semaphore.withPermit { fetchArchiveThreadProbe(httpClient, item.htmlUrl) }
            } ?: ArchiveThreadProbe(statusCode = null, thumbnailUrl = null)
            run {
                if (isMissingArchiveThreadStatus(probe.statusCode)) {
                    null
                } else {
                    val resolvedThumbnail = item.thumbUrl?.takeIf { it.isNotBlank() }
                        ?: probe.thumbnailUrl
                    if (resolvedThumbnail.isNullOrBlank()) {
                        item
                    } else {
                        item.copy(thumbUrl = resolvedThumbnail)
                    }
                }
            }
        }
    }.awaitAll().filterNotNull()
}

private fun isMissingArchiveThreadStatus(statusCode: Int?): Boolean {
    return statusCode == 404 || statusCode == 410
}

private suspend fun fetchArchiveThreadProbe(
    httpClient: FutachaHttp,
    threadUrl: String
): ArchiveThreadProbe {
    if (threadUrl.isBlank()) return ArchiveThreadProbe(statusCode = null, thumbnailUrl = null)
    return try {
        // Streamed and ranged: only the first lines are needed for the thumbnail,
        // and a plain get() received the whole thread for every search result.
        // The port closes the body when the block ends (Ktor: the channel was cancelled in finally).
        httpClient.execute(HttpRequestSpec(
            HttpMethodName.GET,
            threadUrl,
            headers = listOf(
                HttpHeaders.Referrer to threadUrl.substringBeforeLast('/', threadUrl),
                HttpHeaders.Range to "bytes=0-${ARCHIVE_THUMBNAIL_HEAD_MAX_BYTES - 1}",
            ),
            // A failed probe only drops the thumbnail/availability hint; the
            // client's own retries (up to 3 x 75 s) would hold the search.
            retry = RetryOwner.Caller,
        )) { streamed ->
        val statusCode = streamed.status
        if (statusCode !in 200..299) {
            return@execute ArchiveThreadProbe(statusCode = statusCode, thumbnailUrl = null)
        }
        val headHtml = readHttpBoardApiResponseHeadAsString(
            response = streamed,
            maxLines = ARCHIVE_THUMBNAIL_HEAD_MAX_LINES,
            maxBytes = ARCHIVE_THUMBNAIL_HEAD_MAX_BYTES,
            responseReadBufferBytes = ARCHIVE_THUMBNAIL_READ_BUFFER_BYTES,
            maxZeroReadRetries = ARCHIVE_THUMBNAIL_MAX_ZERO_READ_RETRIES,
            zeroReadBackoffMillis = ARCHIVE_THUMBNAIL_ZERO_READ_BACKOFF_MILLIS,
            responseTotalTimeoutMillis = ARCHIVE_THUMBNAIL_RESPONSE_TIMEOUT_MILLIS
        )
        val thumbnailUrl = ARCHIVE_THUMB_IMG_REGEX.find(headHtml)
            ?.groupValues
            ?.getOrNull(1)
            ?.let { normalizeArchiveResourceUrl(it, threadUrl) }
        ArchiveThreadProbe(statusCode = statusCode, thumbnailUrl = thumbnailUrl)
        }
    } catch (e: CancellationException) {
        // Only a cancellation of the search itself ends it; an internal
        // timeout surfacing as a cancellation is just a failed probe.
        currentCoroutineContext().ensureActive()
        ArchiveThreadProbe(statusCode = null, thumbnailUrl = null)
    } catch (e: NetworkException) {
        ArchiveThreadProbe(statusCode = e.statusCode, thumbnailUrl = null)
    } catch (e: Throwable) {
        ArchiveThreadProbe(statusCode = null, thumbnailUrl = null)
    }
}
