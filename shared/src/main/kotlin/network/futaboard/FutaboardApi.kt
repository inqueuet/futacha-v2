package com.valoser.futacha.shared.network.futaboard

import com.valoser.futacha.shared.network.ActionRefusedException
import com.valoser.futacha.shared.network.ActionResultUnknownException
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.network.HttpBoardApiBinarySubmitRequest
import com.valoser.futacha.shared.network.HttpBoardApiTextGetRequest
import com.valoser.futacha.shared.network.HttpBoardApiTextReadMode
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.PostKind
import com.valoser.futacha.shared.network.PostResultUnknownException
import com.valoser.futacha.shared.network.executeHttpBoardApiTextGet
import com.valoser.futacha.shared.network.guessHttpBoardApiMediaContentType
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HOP_FINAL_URL_HEADER
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.MimeType
import com.valoser.futacha.shared.network.http.MultipartPart
import com.valoser.futacha.shared.network.http.RetryOwner
import com.valoser.futacha.shared.network.httpActionResultIsUnknown
import com.valoser.futacha.shared.network.isDefiniteWriteRefusal
import com.valoser.futacha.shared.network.provesTheActionWasNotSent
import com.valoser.futacha.shared.network.readBoundedHttpResponseText
import com.valoser.futacha.shared.network.sanitizeHttpBoardApiUploadFileName
import com.valoser.futacha.shared.network.submitHttpBoardApiBinaryForm
import com.valoser.futacha.shared.network.unconfirmedHttpBoardApiPostResult
import com.valoser.futacha.shared.network.withHttpBoardApiRetry
import com.valoser.futacha.shared.network.url.encodeURLParameter
import com.valoser.futacha.shared.parser.HtmlEntityDecoder
import com.valoser.futacha.shared.site.FUTABOARD_ORIGIN
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.util.cutText
import kotlinx.coroutines.CancellationException

/** The page where the site checks that a person writes; its answer is a cookie the writes then carry. */
internal const val FUTABOARD_CHECK_PAGE_URL = "$FUTABOARD_ORIGIN/captcha_gate.php"

/** What the site's forms take (`MAX_FILE_SIZE`, 「GIF, JPG, PNG, WEBM, MP4. 8000KB まで」). */
private const val FUTABOARD_MAX_FILE_BYTES = 8_192_000L
private val FUTABOARD_EXTENSIONS = setOf("gif", "jpg", "jpeg", "png", "webm", "mp4")

/** The site's own limits. The img board's form has neither a name nor a title. */
internal fun futaboardPostingCapabilities(boardSlug: String): BoardPostingCapabilities = BoardPostingCapabilities(
    maxFileSizeBytes = FUTABOARD_MAX_FILE_BYTES,
    supportedExtensions = FUTABOARD_EXTENSIONS,
    nameAllowed = boardSlug != "img",
    subjectAllowed = boardSlug != "img",
)

/** How a write to ふたボード ended, when it ended for certain; a refusal or a result not known is thrown. */
internal sealed interface FutaboardWriteAnswer {
    /** Taken. [text] is what the caller needs of the answer: a new thread's number, a vote's count, the site's words. */
    data class Taken(val text: String?) : FutaboardWriteAnswer

    /**
     * Not taken: the site first wants its check of the person passed on [page]. A definite refusal, so the same write may
     * be sent again after it.
     */
    data class CheckNeeded(val page: String) : FutaboardWriteAnswer
}

/** One post as the site's form takes it; [threadId] is null for a new thread. */
internal class FutaboardPost(
    val threadId: String?, val name: String, val email: String, val subject: String, val comment: String,
    val password: String, val attachment: SanitizedAttachment?, val textOnly: Boolean
)

/**
 * ふたボード over the app's Futaba port (its cookies and the WebView's User-Agent, see
 * [com.valoser.futacha.shared.network.http.FutabaHopInterceptor]). Reads go through the site's JSON API. A write is sent
 * once: a definite refusal is an [ActionRefusedException] or a plain [NetworkException] (a post), a result not known is
 * an [ActionResultUnknownException] or a [PostResultUnknownException], and nothing here sends a write again.
 */
internal class FutaboardApi(private val client: FutachaHttp) {
    suspend fun catalog(boardUrl: String): String = json("${boardUrl}api.php?mode=json", boardUrl, "catalog")

    suspend fun thread(boardUrl: String, threadId: String): String =
        json("${boardUrl}api.php?mode=json&res=${threadId.encodeURLParameter()}", "${boardUrl}res/$threadId.htm", "thread")

    private suspend fun json(url: String, referer: String, label: String): String = try {
        withHttpBoardApiRetry(
            logTag = TAG, requestAttemptTimeoutMillis = READ_BUDGET_MILLIS, maxAttempts = READ_ATTEMPTS, overallBudgetMillis = READ_BUDGET_MILLIS
        ) {
            executeHttpBoardApiTextGet(
                client = client,
                request = HttpBoardApiTextGetRequest(
                    url = url, referer = referer, errorLabel = label, maxResponseSize = MAX_JSON_BYTES.toLong(), readMode = HttpBoardApiTextReadMode.BODY
                ),
                userAgent = USER_AGENT, accept = "application/json,*/*;q=0.8", acceptLanguage = ACCEPT_LANGUAGE,
                readSmallResponseSummary = { response -> smallTextOrNull(response)?.let(::plain)?.cutText(MAX_REASON_CHARS) },
                readResponseBodyAsString = { response -> readBoundedHttpResponseText(response, BodyStatuses.SuccessOnly, MAX_JSON_BYTES, READ_BUDGET_MILLIS) },
                readResponseHeadAsString = { _, _ -> error("the JSON is read whole") }
            )
        }
    } catch (e: NetworkException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // told as a failed read
        throw NetworkException("Failed to fetch $label from $url: ${e.message}", cause = e)
    }

    // ---- Writes. Each is sent once. ----

    /** そうだね: a GET that counts, so the client's own read retries are off. The answer is the new count. */
    suspend fun vote(boardUrl: String, threadId: String, postId: String): FutaboardWriteAnswer = action(
        "そうだね", VOTE_NOTE, HttpRequestSpec(HttpMethodName.GET, "${boardUrl}sd.php?no=${postId.encodeURLParameter()}", headers = headers(boardUrl, threadId), retry = RetryOwner.Caller)
    ) { text ->
        if (text.isNotEmpty() && text.all { it in '0'..'9' }) FutaboardWriteAnswer.Taken(text) else null
    }

    /** del: 「ok」, 「captcha」 (the site's own del page then asks and sends it), or why not. */
    suspend fun report(boardUrl: String, threadId: String, postId: String): FutaboardWriteAnswer = action(
        "del", CHECK_NOTE, HttpRequestSpec(HttpMethodName.GET, "${boardUrl}abuse.php?postNo=${postId.encodeURLParameter()}&mode=direct", headers = headers(boardUrl, threadId), retry = RetryOwner.Caller)
    ) { text ->
        when (text.lowercase()) {
            "ok" -> FutaboardWriteAnswer.Taken("delしました")
            "captcha" -> FutaboardWriteAnswer.CheckNeeded("${boardUrl}abuse.php?postNo=${postId.encodeURLParameter()}")
            else -> null
        }
    }

    suspend fun delete(boardUrl: String, threadId: String, postId: String, password: String, imageOnly: Boolean): FutaboardWriteAnswer = action(
        "削除", CHECK_NOTE,
        HttpRequestSpec(
            HttpMethodName.POST, "${boardUrl}futaba.php", headers = headers(boardUrl, threadId),
            body = HttpBodySpec.Form(buildList {
                add("mode" to "delete"); add("edit[]" to postId); add("pwd" to password)
                if (imageOnly) add("imageonly" to "on")
            })
        )
    ) { text -> if (DELETED_WORDS in text) FutaboardWriteAnswer.Taken("削除しました") else null }

    /**
     * Sends [request] once and judges its answer: [taken] says what a success (or the site's check) looks like; the
     * site's error block, or words it does not know, are its refusal; an empty answer, a 3xx or a 5xx tells nothing.
     */
    private suspend fun action(
        label: String, unknownNote: String, request: HttpRequestSpec, taken: (String) -> FutaboardWriteAnswer?
    ): FutaboardWriteAnswer = try {
        client.execute(request) { response ->
            val body = try {
                readBoundedHttpResponseText(response, BodyStatuses.AnyStatus("a refusal's words are told to the person"), MAX_ANSWER_BYTES)
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // told as unknown, or the status refuses
                if (response.status in SUCCESSES || httpActionResultIsUnknown(response.status)) throw unknownAction(label, unknownNote, null, e)
                ""
            }
            val said = errorBlockOf(body)
            val reason = (said ?: plain(body)).cutText(MAX_REASON_CHARS)
            // A page the site led on to after the action: its status says nothing about the action itself.
            val movedOn = movedToOf(response, request.url) != null
            when {
                httpActionResultIsUnknown(response.status) || (movedOn && response.status !in SUCCESSES) -> throw unknownAction(label, unknownNote, response.status, null, body)
                response.status !in SUCCESSES -> throw refusedAction(label, reason.ifEmpty { "HTTP ${response.status}" }, response.status, body)
                said != null -> if (needsCheck(body)) FutaboardWriteAnswer.CheckNeeded(FUTABOARD_CHECK_PAGE_URL) else throw refusedAction(label, reason, null, body)
                else -> taken(body.trim()) ?: if (needsCheck(body)) FutaboardWriteAnswer.CheckNeeded(FUTABOARD_CHECK_PAGE_URL)
                    else if (reason.isEmpty()) throw unknownAction(label, unknownNote, response.status, null, body)
                    else throw refusedAction(label, reason, null, body)
            }
        }
    } catch (e: NetworkException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // told as unknown unless it proves the action never left
        if (!provesTheActionWasNotSent(e)) throw unknownAction(label, unknownNote, null, e)
        throw NetworkException("${label}を送れませんでした: ${e.message}", cause = e)
    }

    private fun refusedAction(label: String, reason: String, status: Int?, body: String) =
        ActionRefusedException("${label}できませんでした: $reason", reason = reason, statusCode = status, serverBody = body)

    private fun unknownAction(label: String, note: String, status: Int?, cause: Exception?, body: String? = null) =
        ActionResultUnknownException("${label}の結果を確認できませんでした$note" + (status?.let { " (HTTP $it)" } ?: ""), cause, status, body)

    /** Sends [post] once. The answer of a new thread taken holds its number when the site says it. */
    suspend fun post(boardUrl: String, post: FutaboardPost): FutaboardWriteAnswer {
        val kind = if (post.threadId == null) PostKind.NewThread else PostKind.Reply
        val url = "${boardUrl}futaba.php"
        val failure = if (kind == PostKind.Reply) "返信に失敗しました" else "スレッド作成に失敗しました"
        return submitHttpBoardApiBinaryForm(
            client = client,
            request = HttpBoardApiBinarySubmitRequest(
                url = url, referer = post.threadId?.let { "${boardUrl}res/$it.htm" } ?: "${boardUrl}futaba.htm",
                formData = futaboardPostForm(boardUrl, post), failureMessage = failure, kind = kind
            ),
            userAgent = USER_AGENT, accept = ACCEPT, acceptLanguage = ACCEPT_LANGUAGE
        ) { response -> judgePost(response, kind, url, failure) }
    }

    private suspend fun judgePost(response: HttpResponseView, kind: PostKind, sentTo: String, failure: String): FutaboardWriteAnswer {
        val body = try {
            readBoundedHttpResponseText(response, BodyStatuses.AnyStatus("a refusal's words are told to the person"), MAX_JSON_BYTES)
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // told as refused by the status, or as not confirmed
            if (movedToOf(response, sentTo) == null && isDefiniteWriteRefusal(response.status)) throw NetworkException("$failure (HTTP ${response.status})", cause = e)
            throw unconfirmedHttpBoardApiPostResult(kind, failure, e)
        }
        val said = errorBlockOf(body)
        val movedTo = movedToOf(response, sentTo)
        // After a move the status is of the page led on to: only the site's own words refuse the post then.
        if ((movedTo == null && isDefiniteWriteRefusal(response.status)) || (response.status in SUCCESSES && said != null)) {
            if (needsCheck(body)) return FutaboardWriteAnswer.CheckNeeded(FUTABOARD_CHECK_PAGE_URL)
            val reason = (said ?: plain(body)).cutText(MAX_REASON_CHARS).ifEmpty { "HTTP ${response.status}" }
            throw NetworkException("$failure: $reason", serverBody = body)
        }
        val threadNo = movedTo?.let { threadNumberOf(it, sentTo) } ?: refreshRegex.find(body)?.groupValues?.get(1)?.let { threadNumberOf(it, sentTo) }
        val taken = threadNo != null || (response.status in SUCCESSES && refreshRegex.containsMatchIn(body))
        // Neither its success page nor a refusal: the post may have been taken, so it is never told as a failure.
        if (!taken) throw PostResultUnknownException(
            kind, "送信結果を確認できませんでした。スレッドを確認してから再送してください。$failure (HTTP ${response.status})", statusCode = response.status, serverBody = body
        )
        return FutaboardWriteAnswer.Taken(threadNo.takeIf { kind == PostKind.NewThread })
    }

    /** Where a redirect led, or null when the answer is of the address asked. */
    private fun movedToOf(response: HttpResponseView, sentTo: String): String? =
        (response.headers[HOP_FINAL_URL_HEADER] ?: response.finalUrl).takeIf { it != sentTo }

    private fun headers(boardUrl: String, threadId: String) = listOf(
        HttpHeaders.UserAgent to USER_AGENT, HttpHeaders.Accept to "*/*", HttpHeaders.AcceptLanguage to ACCEPT_LANGUAGE,
        HttpHeaders.CacheControl to "no-cache", HttpHeaders.Pragma to "no-cache", HttpHeaders.Referrer to "${boardUrl}res/$threadId.htm",
    )

    private suspend fun smallTextOrNull(response: HttpResponseView): String? = try {
        readBoundedHttpResponseText(response, BodyStatuses.AnyStatus("a failure's words, for the message"), MAX_ANSWER_BYTES)
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") unread: Exception) {
        null // The status alone is told then.
    }

    private companion object {
        const val TAG = "FutaboardApi"
        /** Replaced by the device's WebView's on each hop, which is also the one that passes the site's check. */
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Mobile Safari/537.36"
        const val ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        const val ACCEPT_LANGUAGE = "ja-JP,ja;q=0.9,en-US;q=0.8,en;q=0.7"
        const val READ_BUDGET_MILLIS = 70_000L
        const val READ_ATTEMPTS = 2
        /** A thread of 1,000 posts is 0.3 MB; the tree of one this large still fits a small heap. */
        const val MAX_JSON_BYTES = 8 * 1024 * 1024
        const val MAX_ANSWER_BYTES = 64 * 1024
        const val MAX_REASON_CHARS = 160
        const val VOTE_NOTE = "（加算されている可能性があります）"
        const val CHECK_NOTE = "。スレッドを再読み込みして確認してください"
        const val DELETED_WORDS = "件処理しました"
        val SUCCESSES = 200..299
    }
}

private val errorBlockRegex = Regex("<div id=[\"']?errorMessage[\"']?[^>]*>([^<]*)", RegexOption.IGNORE_CASE)
private val refreshRegex = Regex("<meta[^>]*http-equiv=[\"']?refresh[\"']?[^>]*url=[\"']?([^\"'>$REGEX_SPACE]+)", RegexOption.IGNORE_CASE)

/** The number of the ふたボード thread [address] names, written whole or as a link of the page [from]; null for any other. */
private fun threadNumberOf(address: String, from: String): String? =
    runCatching { java.net.URI(from).resolve(address.trim()).toString() }.getOrNull()
        ?.takeIf(::isFutaboardUrl)?.let { canonicalizeThreadUrl(it)?.threadNo }
private val hiddenPartRegex = Regex("<(script|style|title)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val anyTagRegex = Regex("<[^>]*>")
private val spacesRegex = Regex("[$REGEX_SPACE]+")

private fun errorBlockOf(body: String): String? = errorBlockRegex.find(body)?.groupValues?.get(1)?.let(::plain)

/** The mark the site puts in its refusal when its check of the person has not been passed (or no longer counts). */
private fun needsCheck(body: String): Boolean = errorBlockOf(body)?.contains("(captcha-error)", ignoreCase = true) == true

private fun plain(html: String): String =
    HtmlEntityDecoder.decode(html.replace(hiddenPartRegex, " ").replace(anyTagRegex, " ")).replace(spacesRegex, " ").trim()

/** The site's form, field by field. The attachment went through the location strip ([SanitizedAttachment]). */
internal fun futaboardPostForm(boardUrl: String, post: FutaboardPost): List<MultipartPart> = buildList {
    val limits = futaboardPostingCapabilities(boardUrl.trimEnd('/').substringAfterLast('/'))
    val file = post.attachment?.takeIf { !post.textOnly && it.bytes.isNotEmpty() }
    if (file != null) {
        if (file.bytes.size > limits.maxFileSizeBytes) throw NetworkException("添付ファイルが投稿先のサイズ上限を超えています")
        if (file.fileName.substringAfterLast('.', "").lowercase() !in limits.supportedExtensions) {
            throw NetworkException("この投稿先では指定された添付形式を利用できません")
        }
    }
    add(MultipartPart.Text("mode", "regist"))
    post.threadId?.let { add(MultipartPart.Text("resto", it)) }
    add(MultipartPart.Text("MAX_FILE_SIZE", FUTABOARD_MAX_FILE_BYTES.toString()))
    if (limits.nameAllowed) add(MultipartPart.Text("name", post.name))
    add(MultipartPart.Text("email", post.email))
    if (limits.subjectAllowed) add(MultipartPart.Text("sub", post.subject))
    add(MultipartPart.Text("com", post.comment))
    add(MultipartPart.Text("pwd", post.password))
    if (file == null) {
        add(MultipartPart.Text("textonly", "on"))
    } else {
        val name = sanitizeHttpBoardApiUploadFileName(file.fileName, "upload.bin")
        add(MultipartPart.Binary("upfile", file.bytes, listOf(
            HttpHeaders.ContentDisposition to "filename=\"$name\"",
            HttpHeaders.ContentType to guessHttpBoardApiMediaContentType(
                fileName = name, webpContentType = MimeType.parse("image/webp"), webmContentType = MimeType.parse("video/webm"),
                bmpContentType = MimeType.parse("image/bmp"), mp4ContentType = MimeType.parse("video/mp4")
            ).toString(),
        )))
    }
}
