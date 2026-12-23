package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.HttpTimeouts
import com.valoser.futacha.shared.network.http.MultipartPart
import com.valoser.futacha.shared.network.http.HttpHeaders
import kotlin.coroutines.cancellation.CancellationException

internal enum class HttpBoardApiPostResponseMode(val kind: PostKind) {
    CREATE_THREAD(PostKind.NewThread),
    REPLY(PostKind.Reply)
}

internal data class HttpBoardApiBinarySubmitRequest(
    val url: String,
    val referer: String,
    val formData: List<MultipartPart>,
    val failureMessage: String,
    val kind: PostKind,
)

/**
 * A multipart post may upload several MiB. The clients' 75 s request timeout
 * covered the whole upload, so a large attachment on a slow line always
 * failed; the socket timeout still catches a stalled transfer.
 */
internal const val HTTP_BOARD_API_MULTIPART_REQUEST_TIMEOUT_MILLIS = 5L * 60L * 1000L

internal suspend fun <T> submitHttpBoardApiBinaryForm(
    client: FutachaHttp,
    request: HttpBoardApiBinarySubmitRequest,
    userAgent: String,
    accept: String,
    acceptLanguage: String,
    handleResponse: suspend (HttpResponseView) -> T
): T {
    var responseReceived = false
    return try {
        // Streamed: the response body is read by [handleResponse] with a bound
        // instead of being buffered whole by submitFormWithBinaryData().
        client.execute(HttpRequestSpec(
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
            body = HttpBodySpec.Multipart(request.formData),
            timeouts = HttpTimeouts(requestMillis = HTTP_BOARD_API_MULTIPART_REQUEST_TIMEOUT_MILLIS),
        )) { response ->
            responseReceived = true
            handleResponse(response)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Explicit HTTP/server refusals keep their own message. A failure to
        // read the body is classified as unconfirmed by the response handler.
        if (responseReceived) throw e
        // Refused before anything was sent: a plain failure (it was told as a result not known, to check the thread).
        if (e is RequestNotSentException) throw e
        throw unconfirmedHttpBoardApiPostResult(request.kind, request.failureMessage, e)
    }
}

internal fun unconfirmedHttpBoardApiPostResult(kind: PostKind, failureMessage: String, cause: Exception): PostResultUnknownException =
    PostResultUnknownException(kind, "送信結果を確認できませんでした。スレッドを確認してから再送してください。$failureMessage: ${cause.message}", cause = cause)

internal fun resolveHttpBoardApiPostResponseOrThrow(
    mode: HttpBoardApiPostResponseMode,
    responseBody: String,
    logTag: String,
    redirectedRequestUrl: String? = null
): String? {
    // A followed 302/303 leading to an actual thread page is success. Its user-written
    // posts and form help may contain error words; never interpret those as a refusal.
    val redirectedId = redirectedRequestUrl?.let(::tryExtractHttpBoardApiThreadId)
    val isThreadPage = Regex("""<div(?![A-Za-z0-9_])[^>]*class[${REGEX_SPACE}]*=[${REGEX_SPACE}]*(?:"thre"|'thre'|thre(?:[${REGEX_SPACE}]|>))""", RegexOption.IGNORE_CASE).containsMatchIn(responseBody)
    if (redirectedId != null && isThreadPage) {
        return if (mode == HttpBoardApiPostResponseMode.CREATE_THREAD) redirectedId else null
    }
    // An explicit refusal always wins over incidental links or a redirect URL. A success page's own 「お待ち下さい」 is not
    // one (isHttpBoardApiClearSuccessPage).
    val clearSuccess = isHttpBoardApiClearSuccessPage(responseBody)
    extractHttpBoardApiServerError(responseBody)?.takeUnless { clearSuccess }?.let { detail ->
        throw NetworkException(buildHttpBoardApiPostingFailureMessage(if (mode == HttpBoardApiPostResponseMode.REPLY) "返信に失敗しました" else "スレッド作成に失敗しました", detail), serverBody = responseBody)
    }
    return when (mode) {
        HttpBoardApiPostResponseMode.CREATE_THREAD -> {
            // A non-ajax post answered with 302/303 lands on the new thread's
            // res/NNN.htm; that URL identifies it more reliably than its page,
            // which also links other threads.
            redirectedRequestUrl?.let(::tryExtractHttpBoardApiThreadId)?.let { return it }
            val extractedThreadId = tryExtractHttpBoardApiThreadId(responseBody)
            if (!extractedThreadId.isNullOrBlank() && isSuccessfulHttpBoardApiPostResponse(responseBody)) {
                return extractedThreadId
            }
            val jsonThreadId = tryParseHttpBoardApiThreadIdFromJson(responseBody)
            if (jsonThreadId != null) {
                return jsonThreadId
            }
            val errorDetail = extractHttpBoardApiServerError(responseBody)?.takeUnless { clearSuccess }
            val summary = summarizeHttpBoardApiResponse(responseBody)
            if (errorDetail != null) {
                logHttpBoardApiPostingFailureClassification(
                    logTag = logTag,
                    operation = "create-thread",
                    detail = errorDetail
                )
                throw NetworkException(
                    buildHttpBoardApiPostingFailureMessage(
                        prefix = "スレッド作成に失敗しました",
                        detail = errorDetail
                    ),
                    serverBody = responseBody
                )
            }
            if (isSuccessfulHttpBoardApiPostResponse(responseBody)) {
                Logger.w(logTag, "Thread created but thread ID was not found in response")
                null
            } else {
                logHttpBoardApiPostingFailureClassification(
                    logTag = logTag,
                    operation = "create-thread-id-resolution",
                    detail = summary
                )
                // Neither a success nor a refusal: the thread may have been made.
                throw PostResultUnknownException(
                    PostKind.NewThread,
                    buildHttpBoardApiPostingFailureMessage(
                        prefix = "スレッドIDの取得に失敗しました",
                        detail = summary
                    ),
                    serverBody = responseBody
                )
            }
        }

        HttpBoardApiPostResponseMode.REPLY -> {
            if (!isSuccessfulHttpBoardApiPostResponse(responseBody)) {
                val errorDetail = extractHttpBoardApiServerError(responseBody)
                val summary = summarizeHttpBoardApiResponse(responseBody)
                val detail = errorDetail ?: summary
                logHttpBoardApiPostingFailureClassification(
                    logTag = logTag,
                    operation = "reply",
                    detail = detail
                )
                val message = buildHttpBoardApiPostingFailureMessage(prefix = "返信に失敗しました", detail = detail)
                // A refusal the page says; a page that says neither a success nor a refusal leaves the result unknown
                // (the reply may have been taken).
                if (errorDetail != null) throw NetworkException(message, serverBody = responseBody)
                throw PostResultUnknownException(PostKind.Reply, message, serverBody = responseBody)
            }
            tryExtractHttpBoardApiThisNo(responseBody)
        }
    }
}
