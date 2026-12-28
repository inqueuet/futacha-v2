package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.util.sanitizeForShiftJis
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.url.Parameters
import kotlin.coroutines.cancellation.CancellationException

internal data class HttpBoardApiShortFormRequest(
    val url: String,
    val referer: String,
    val formParameters: Parameters,
    val failureMessage: String,
    val responseFailureMessage: String,
    /** The action named in the message when a 2xx body cannot be read (L83), e.g. "本人削除". */
    val actionLabel: String,
    /** Pre-encoded application/x-www-form-urlencoded body; when set it is sent instead of [formParameters]. */
    val encodedBody: String? = null
)

/** Part of every message for an action whose 2xx answer could not be read (L83). */
internal const val HTTP_BOARD_API_ACTION_RESULT_UNCONFIRMED = "の結果を確認できませんでした"

/**
 * A deletion, del request or vote got a 2xx whose body could not be read: the server may
 * or may not have applied it, so it is neither a success nor a plain failure (L83).
 */
internal fun unconfirmedHttpBoardApiActionResult(action: String, note: String, cause: Exception): ActionResultUnknownException =
    ActionResultUnknownException("$action$HTTP_BOARD_API_ACTION_RESULT_UNCONFIRMED$note: ${cause.message}", cause = cause)

/**
 * Whether an action (a deletion, a del request, a vote) answered with [status] may have been applied: a redirect not
 * followed is how a board answers one it took, and a 5xx can come from the server in front after the board did the work
 * (a gateway's time-out). Told as a plain failure, the person sent it again. A 4xx is the site's refusal.
 */
internal fun httpActionResultIsUnknown(status: Int): Boolean = status in 300..399 || status >= 500

/**
 * Whether [failure] of an action that got no answer proves the server never had it: refused before it was sent, no
 * address found, or no connection made. Anything else (a read that timed out, a connection cut) may have been applied.
 */
internal fun provesTheActionWasNotSent(failure: Throwable): Boolean =
    generateSequence(failure) { it.cause }.take(MAX_CAUSES_LOOKED_AT).any { cause ->
        cause is RequestNotSentException || cause is java.net.UnknownHostException || cause is java.net.ConnectException ||
            (cause is java.net.SocketTimeoutException && cause.message.orEmpty().contains("connect", ignoreCase = true))
    }

private const val MAX_CAUSES_LOOKED_AT = 8

/** What a deletion or a del request whose result is not known asks of the person. */
private const val CHECK_THE_THREAD_NOTE = "。スレッドを再読み込みして確認してください"

private const val FORM_URL_ENCODE_SAFE = "-._~"

/**
 * application/x-www-form-urlencoded body whose text is percent-encoded with [encoding] instead of UTF-8.
 * ASCII-only input yields the same bytes as Ktor's formUrlEncode (space as '+').
 */
internal fun buildHttpBoardApiFormUrlEncodedBody(
    fields: List<Pair<String, String>>,
    encoding: HttpBoardApiPostEncoding
): String {
    fun encode(text: String): String {
        val bytes = if (text.all { it.code < 0x80 }) {
            text.encodeToByteArray()
        } else when (encoding) {
            HttpBoardApiPostEncoding.SHIFT_JIS ->
                TextEncoding.encodeToShiftJis(sanitizeForShiftJis(text).sanitizedText)
            HttpBoardApiPostEncoding.UTF8 -> text.encodeToByteArray()
        }
        val out = StringBuilder(bytes.size)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            when {
                v < 0x80 && (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in FORM_URL_ENCODE_SAFE) -> out.append(c)
                v == 0x20 -> out.append('+')
                else -> {
                    out.append('%')
                    out.append("0123456789ABCDEF"[v shr 4])
                    out.append("0123456789ABCDEF"[v and 0x0F])
                }
            }
        }
        return out.toString()
    }
    return fields.joinToString("&") { (name, value) -> "${encode(name)}=${encode(value)}" }
}

internal suspend fun executeHttpBoardApiShortFormRequest(
    client: FutachaHttp,
    request: HttpBoardApiShortFormRequest,
    userAgent: String,
    accept: String,
    acceptLanguage: String,
    readSmallResponseSummary: suspend (HttpResponseView) -> String?,
    readSmallResponseBody: suspend (HttpResponseView) -> String? = readSmallResponseSummary,
    /**
     * Reads a refused (non-2xx) answer whole, so the failure can carry it as [NetworkException.serverBody] (M87).
     * The message still shows its first line, the same as [readSmallResponseSummary]. Null keeps the summary only.
     */
    readRefusedResponseBody: (suspend (HttpResponseView) -> String?)? = null
): String {
    // Streamed so the small-response reader bounds the body; submitForm()
    // buffered the whole response before it could be checked.
    val statement = try {
        HttpRequestSpec(
            method = HttpMethodName.POST,
            url = request.url,
            headers = listOf(
                HttpHeaders.UserAgent to userAgent,
                HttpHeaders.Accept to accept,
                HttpHeaders.AcceptLanguage to acceptLanguage,
                HttpHeaders.CacheControl to "no-cache",
                HttpHeaders.Pragma to "no-cache",
                HttpHeaders.Referrer to request.referer,
            ),
            body = request.encodedBody?.let { HttpBodySpec.Text(it, "application/x-www-form-urlencoded") }
                ?: request.formParameters.toFormBody(),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw NetworkException("${request.failureMessage}: ${e.message}", cause = e)
    }
    var answered = ""
    val failure: NetworkException? = try {
        client.execute(statement) { response ->
            if (response.status !in 200..299) {
                val raw = readRefusedResponseBody?.invoke(response)
                val detail = if (readRefusedResponseBody != null) raw?.let(::summarizeSmallHttpBoardApiResponseBody)
                    else readSmallResponseSummary(response)
                val suffix = detail?.let { ": $it" }.orEmpty()
                if (httpActionResultIsUnknown(response.status)) {
                    ActionResultUnknownException(
                        "${request.actionLabel}$HTTP_BOARD_API_ACTION_RESULT_UNCONFIRMED$CHECK_THE_THREAD_NOTE (HTTP ${response.status}$suffix)",
                        statusCode = response.status,
                        serverBody = raw
                    )
                } else {
                    ActionRefusedException(
                        "${request.responseFailureMessage} (HTTP ${response.status}$suffix)",
                        reason = detail ?: "HTTP ${response.status}",
                        statusCode = response.status,
                        serverBody = raw
                    )
                }
            } else {
                // A body that could not be read is not an empty (successful) one:
                // the deletion may or may not have happened (L83). Not resent.
                val body = try {
                    readSmallResponseBody(response)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw unconfirmedHttpBoardApiActionResult(request.actionLabel, CHECK_THE_THREAD_NOTE, e)
                }
                // Futaba answers a rejected deletion (wrong key, missing post,
                // duplicate request...) with HTTP 200 and the reason as text.
                answered = body.orEmpty()
                extractHttpBoardApiShortFormFailure(body)
                    ?.let { detail -> ActionRefusedException("${request.responseFailureMessage}: $detail", reason = detail, serverBody = body) }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: NetworkException) {
        throw e
    } catch (e: Exception) {
        if (!provesTheActionWasNotSent(e)) throw unconfirmedHttpBoardApiActionResult(request.actionLabel, CHECK_THE_THREAD_NOTE, e)
        throw NetworkException("${request.failureMessage}: ${e.message}", cause = e)
    }
    failure?.let { throw it }
    return answered
}

internal suspend fun initializeHttpBoardApiCatalogSetup(
    client: FutachaHttp,
    board: String,
    settings: CatalogFetchSettings,
    userAgent: String,
    accept: String,
    acceptLanguage: String,
    logTag: String,
    requestAttemptTimeoutMillis: Long,
    maxAttempts: Int = 3,
    readSmallResponseSummary: suspend (HttpResponseView) -> String?
) {
    val normalizedSettings = settings.normalized()
    val boardBase = BoardUrlResolver.resolveBoardBaseUrl(board)
    val url = buildString {
        append(boardBase)
        if (!boardBase.endsWith("/")) append('/')
        append("futaba.php?mode=catset")
    }
    try {
        withHttpBoardApiRetry(
            logTag = logTag,
            requestAttemptTimeoutMillis = requestAttemptTimeoutMillis,
            maxAttempts = maxAttempts
        ) {
            client.execute(HttpRequestSpec(
                method = HttpMethodName.POST,
                url = url,
                headers = listOf(
                    HttpHeaders.UserAgent to userAgent,
                    HttpHeaders.Accept to accept,
                    HttpHeaders.AcceptLanguage to acceptLanguage,
                    HttpHeaders.CacheControl to "max-age=0",
                    HttpHeaders.Referrer to url,
                ),
                body = Parameters.build {
                    append("mode", "catset")
                    append("cx", normalizedSettings.columns.toString())
                    append("cy", normalizedSettings.rows.toString())
                    append("cl", normalizedSettings.titleLines.toString())
                    append("cm", "0")
                    append("ci", "0")
                    if (normalizedSettings.showVisitedHistory) {
                        append("vh", "on")
                    }
                }.toFormBody()
            )) { response ->
                if (response.status !in 200..299) {
                    val detail = readSmallResponseSummary(response)
                    val suffix = detail?.let { ": $it" }.orEmpty()
                    val errorMsg = "HTTP error ${response.status} when fetching catalog setup from $url$suffix"
                    Logger.w(logTag, errorMsg)
                    throw NetworkException(errorMsg, response.status)
                }
                readSmallResponseSummary(response)
            }

            Logger.i(
                logTag,
                "Catalog setup cookies initialized for board=$board " +
                    "(cx=${normalizedSettings.columns}, cy=${normalizedSettings.rows})"
            )
        }
    } catch (e: NetworkException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val errorMsg = "Failed to fetch catalog setup from $url: ${e.message}"
        Logger.e(logTag, errorMsg, e)
        throw NetworkException(errorMsg, cause = e)
    }
}

/** Ktor's form parameters as the port's form body, in the same order (FormDataContent wrote them so). */
internal fun Parameters.toFormBody(): HttpBodySpec.Form =
    HttpBodySpec.Form(entries().flatMap { (name, values) -> values.map { name to it } })
