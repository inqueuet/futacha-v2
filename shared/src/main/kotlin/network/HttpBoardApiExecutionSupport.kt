package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.RetryOwner
import com.valoser.futacha.shared.network.http.HttpHeaders
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

internal suspend fun <T> withHttpBoardApiRetry(
    logTag: String,
    requestAttemptTimeoutMillis: Long,
    maxAttempts: Int = 3,
    initialDelayMillis: Long = 500,
    /**
     * Optional budget shared by all attempts. An attempt may then use whatever
     * is left of it (capped by [requestAttemptTimeoutMillis]), so a slow but
     * progressing download is not restarted from scratch at a fixed attempt
     * timeout; stalls are still caught by the body reader's idle timeout.
     */
    overallBudgetMillis: Long? = null,
    block: suspend () -> T
): T {
    val safeMaxAttempts = maxAttempts.coerceIn(1, 10)
    val safeAttemptTimeoutMillis = requestAttemptTimeoutMillis.coerceIn(1L, 2L * 60L * 1000L)
    val budgetStart = TimeSource.Monotonic.markNow()
    val safeOverallBudgetMillis = overallBudgetMillis?.coerceIn(1L, 10L * 60L * 1000L)
    var attempt = 0
    var delayMillis = initialDelayMillis.coerceIn(0L, 5_000L)
    while (true) {
        val attemptTimeoutMillis = if (safeOverallBudgetMillis == null) {
            safeAttemptTimeoutMillis
        } else {
            val remaining = safeOverallBudgetMillis - budgetStart.elapsedNow().inWholeMilliseconds
            if (remaining <= 0L) {
                throw NetworkException(
                    "Request timed out after $safeOverallBudgetMillis ms (attempts=$attempt)"
                )
            }
            minOf(remaining, safeAttemptTimeoutMillis)
        }
        try {
            return withTimeout(attemptTimeoutMillis) {
                block()
            }
        } catch (e: TimeoutCancellationException) {
            // An expired caller deadline (for example the history refresh's
            // per-thread budget) arrives as the same exception type. That is a
            // cancellation of this call, not a slow attempt to retry or to
            // report as a network error.
            currentCoroutineContext().ensureActive()
            attempt += 1
            if (attempt >= safeMaxAttempts) {
                throw NetworkException(
                    "Request timed out after $attemptTimeoutMillis ms (attempts=$attempt)",
                    cause = e
                )
            }
            Logger.w(logTag, "Retrying request after timeout on attempt $attempt/$safeMaxAttempts")
            if (delayMillis > 0L) {
                delay(delayMillis)
            }
            delayMillis = nextHttpBoardApiRetryDelayMillis(delayMillis)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            attempt += 1
            if (attempt >= safeMaxAttempts || !shouldRetryHttpBoardApiRequest(e)) {
                throw e
            }
            Logger.w(
                logTag,
                "Retrying request after attempt $attempt due to ${e::class.simpleName}: ${e.message}"
            )
            if (delayMillis > 0L) {
                delay(delayMillis)
            }
            delayMillis = nextHttpBoardApiRetryDelayMillis(delayMillis)
        }
    }
}

internal suspend fun getOrLoadHttpBoardApiPostingConfig(
    board: String,
    cache: HttpBoardApiThreadSafeLruCache<String, HttpBoardApiPostingConfig>,
    locksGuard: Mutex,
    locks: MutableMap<String, HttpBoardApiPostingConfigLockEntry>,
    fallbackChrencValue: String,
    logTag: String,
    fetchPostingConfig: suspend () -> HttpBoardApiPostingConfig
): HttpBoardApiPostingConfig {
    cache.get(board)?.let { return it }
    val lockEntry = locksGuard.withLock {
        locks.getOrPut(board) { HttpBoardApiPostingConfigLockEntry(Mutex()) }
            .also { it.holders += 1 }
    }
    return try {
        lockEntry.mutex.withLock {
            cache.get(board)?.let { return@withLock it }
            try {
                val fetched = fetchPostingConfig()
                if (!fetched.fromFallback && fetched.cacheable) {
                    cache.put(board, fetched)
                }
                fetched
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(
                    logTag,
                    "Posting form unavailable for board '$board'; POST cancelled"
                )
                throw NetworkException("投稿フォームを取得できないため送信していません。下書きを保持して再度お試しください: ${e.message}", cause = e)
            }
        }
    } finally {
        withContext(NonCancellable) {
            locksGuard.withLock {
                val current = locks[board]
                if (current === lockEntry) {
                    current.holders -= 1
                    if (current.holders <= 0 && !current.mutex.isLocked) {
                        locks.remove(board)
                    }
                }
            }
        }
    }
}

internal const val HTTP_BOARD_API_POSTING_CONFIG_TIMEOUT_MILLIS = 30_000L

internal suspend fun fetchHttpBoardApiPostingConfig(
    client: FutachaHttp,
    board: String,
    threadId: String?,
    userAgent: String,
    accept: String,
    acceptLanguage: String,
    cacheControl: String,
    logTag: String,
    fallbackChrencValue: String,
    readSmallResponseSummary: suspend (HttpResponseView) -> String?,
    readResponseBodyAsString: suspend (HttpResponseView) -> String,
    timeoutMillis: Long = HTTP_BOARD_API_POSTING_CONFIG_TIMEOUT_MILLIS
): HttpBoardApiPostingConfig {
    val boardBase = BoardUrlResolver.resolveBoardBaseUrl(board)
    val url = threadId
        ?.let { BoardUrlResolver.resolveThreadUrl(board, it) }
        ?: buildString {
            append(boardBase)
            if (!boardBase.endsWith("/")) append('/')
            append("futaba.htm")
        }
    // This fetch precedes every post. Without a bound, the platform retry plugin
    // (up to 3 attempts x the 75 s request timeout on Android) could hold the post for
    // minutes on a bad network; a failure here must stop the post.
    return withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
        // Streamed: get() buffered the whole page (for a reply, the whole
        // thread) before the reader could bound it or stop early.
        client.execute(HttpRequestSpec(
            HttpMethodName.GET, url,
            headers = listOf(
                HttpHeaders.UserAgent to userAgent,
                HttpHeaders.Accept to accept,
                HttpHeaders.AcceptLanguage to acceptLanguage,
                HttpHeaders.CacheControl to cacheControl,
            ),
            retry = RetryOwner.Caller,
        )) { response ->
            readHttpBoardApiPostingConfigResponse(
                response = response,
                expectedThreadId = threadId,
                board = board,
                url = url,
                logTag = logTag,
                fallbackChrencValue = fallbackChrencValue,
                readSmallResponseSummary = readSmallResponseSummary,
                readResponseBodyAsString = readResponseBodyAsString
            )
        }
    } ?: throw NetworkException("Timed out after ${timeoutMillis}ms fetching posting config from $url")
}

private suspend fun readHttpBoardApiPostingConfigResponse(
    response: HttpResponseView,
    expectedThreadId: String?,
    board: String,
    url: String,
    logTag: String,
    fallbackChrencValue: String,
    readSmallResponseSummary: suspend (HttpResponseView) -> String?,
    readResponseBodyAsString: suspend (HttpResponseView) -> String
): HttpBoardApiPostingConfig {
    try {
        if (response.status !in 200..299) {
            val detail = readSmallResponseSummary(response)
            val suffix = detail?.let { ": $it" }.orEmpty()
            throw NetworkException("HTTP error ${response.status} when fetching posting config from $url$suffix")
        }
        val html = extractHttpBoardApiPostingForm(readResponseBodyAsString(response))
        val fields = parseHttpBoardApiPostingFieldNames(html)
        if (!fields.containsAll(setOf("mode", "com", "email", "pwd", "chrenc")) ||
            (expectedThreadId != null && parseHttpBoardApiInputValue(html, "resto") != expectedThreadId)) {
            throw NetworkException("投稿先のフォームを確認できないため送信していません。スレッドを更新して確認してください")
        }
        val chrencValue = parseHttpBoardApiChrencValue(html)
        val hashValue = parseHttpBoardApiInputValue(html, "hash")
        val ptuaValue = parseHttpBoardApiInputValue(html, "ptua")
        val maxFileSizeBytes = parseHttpBoardApiInputValue(html, "MAX_FILE_SIZE")?.toLongOrNull()
        val supportedExtensions = parseHttpBoardApiPostingExtensions(html)
        if (chrencValue.isNullOrBlank() || hashValue.isNullOrBlank() || ptuaValue.isNullOrBlank()) {
            throw NetworkException("投稿フォームの必須情報が不足しているため送信していません")
        }
        return resolveHttpBoardApiPostingConfig(
            chrencValue = chrencValue,
            fallbackChrencValue = fallbackChrencValue,
            hashValue = hashValue,
            ptuaValue = ptuaValue,
            maxFileSizeBytes = maxFileSizeBytes,
            // Apply the same current-server exceptions as the attachment picker.
            // An absent list keeps the existing unrestricted sender fallback.
            supportedExtensions = if (supportedExtensions.isEmpty()) emptySet() else
                resolveBoardPostingCapabilities(board, maxFileSizeBytes, supportedExtensions).supportedExtensions,
            cacheable = false
        ).copy(formFields = parseHttpBoardApiPostingFieldNames(html))
    } finally {
        // Body lifecycle is managed in readResponseBodyAsString.
    }
}

private val HTTP_BOARD_API_ATTACHMENT_LINE_REGEX = Regex(
    pattern = "添付可能[：:]?[${REGEX_SPACE}]*([^<\\r\\n]{1,160})",
    options = setOf(RegexOption.IGNORE_CASE)
)
private val HTTP_BOARD_API_ATTACHMENT_EXTENSION_REGEX = Regex(
    pattern = "(?iu)(?:^|[^A-Z0-9])(GIF|JPE?G|PNG|WEBP|WEBM|MP4)(?=$|[^A-Z0-9])"
)

internal fun parseHttpBoardApiPostingExtensions(html: String): Set<String> {
    val line = HTTP_BOARD_API_ATTACHMENT_LINE_REGEX.find(html)?.groupValues?.getOrNull(1).orEmpty()
    return HTTP_BOARD_API_ATTACHMENT_EXTENSION_REGEX.findAll(line)
        .map { it.groupValues[1].lowercase() }
        .flatMap { extension ->
            if (extension == "jpg" || extension == "jpeg") sequenceOf("jpg", "jpeg")
            else sequenceOf(extension)
        }
        .toSet()
}

private fun nextHttpBoardApiRetryDelayMillis(delayMillis: Long): Long {
    return if (delayMillis >= 2_500L) {
        5_000L
    } else {
        (delayMillis * 2).coerceAtMost(5_000L)
    }
}

internal fun extractHttpBoardApiPostingForm(html: String): String {
    val forms = Regex("<form(?![A-Za-z0-9_])[^>]*>.*?</form[${REGEX_SPACE}]*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    return forms.findAll(html).map { it.value }.firstOrNull {
        parseHttpBoardApiInputValue(it, "mode") == "regist"
    } ?: throw NetworkException("投稿フォームが見つからないため送信していません")
}

internal fun parseHttpBoardApiPostingFieldNames(html: String): Set<String> =
    Regex("""<(?:input|textarea|select)(?![A-Za-z0-9_])[^>]*(?<![A-Za-z0-9_])name[${REGEX_SPACE}]*=[${REGEX_SPACE}]*(?:"([^"]+)"|'([^']+)'|([^${REGEX_SPACE}>]+))""", RegexOption.IGNORE_CASE)
        .findAll(html).map { match -> match.groupValues.drop(1).first { it.isNotEmpty() } }.toSet()
