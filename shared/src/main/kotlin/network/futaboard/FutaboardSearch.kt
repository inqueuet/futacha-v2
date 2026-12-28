package com.valoser.futacha.shared.network.futaboard

import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.network.FutabaServerSearchResult
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpBodySpec
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.RetryOwner
import com.valoser.futacha.shared.network.readBoundedHttpResponseText
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.withSilenceLimit
import kotlinx.coroutines.withContext

/** The address of the board on ふたボード whose posts can be searched, or null for any other board. */
internal fun futaboardSearchBoard(boardUrl: String): String? =
    if (!isFutaboardUrl(boardUrl)) null
    else canonicalizeBoardUrl(boardUrl)?.trimEnd('/')?.takeIf { it.length > "https://".length && it.substringAfter("://").contains('/') }?.plus("/")

/**
 * The site's own post search. Its form is a POST (a GET answers without looking), but it changes nothing there. Sent
 * once, at the person's press.
 */
internal suspend fun searchFutaboardPosts(client: FutachaHttp, boardUrl: String, query: String): List<FutabaServerSearchResult> = withSilenceLimit(20_000) {
    val board = requireNotNull(futaboardSearchBoard(boardUrl)) { "ふたボードの板を選んでください" }
    val word = query.trim()
    require(word.isNotEmpty() && word.length <= 200) { "検索語は1〜200字で入力してください" }
    client.execute(HttpRequestSpec(
        HttpMethodName.POST, "${board}search.php",
        headers = listOf(HttpHeaders.Referrer to "${board}search.php"),
        body = HttpBodySpec.Form(listOf("keyword" to word)),
        retry = RetryOwner.Caller,
    )) { response ->
        check(response.status in 200..299) { "検索できませんでした（HTTP ${response.status}）" }
        val html = readBoundedHttpResponseText(response, BodyStatuses.SuccessOnly, MAX_SEARCH_PAGE_BYTES)
        withContext(AppDispatchers.parsing) { parseFutaboardSearch(html, board) }
    }
}

private const val MAX_SEARCH_PAGE_BYTES = 2 * 1024 * 1024
private const val MAX_FOUND = 500
private const val RESULT_HEADING_END = "の検索結果</h4>"
private const val THREAD_HEADING = "<h3><a href=\"res/"
private const val POST_NUMBER = "<span class=\"cno\">No."
private const val BODY_START = "<blockquote>"
private const val BODY_END = "</blockquote>"
private const val UNREADABLE = "検索結果を読み取れませんでした"
private val dateRegex = Regex("""[0-9]{2}/[0-9]{2}/[0-9]{2}\([^)<]{1,3}\)[0-9]{2}:[0-9]{2}(?::[0-9]{2})?""")
private val thumbnailRegex = Regex("""<img src="(thumb/[A-Za-z0-9_-]{1,64}\.[a-z0-9]{2,5})"""")

/**
 * The posts of the site's result page, thread by thread. A page without the result's heading (the form alone, a notice)
 * and one whose threads show no post are not "nothing found": they are told as unreadable. Links of the page are not
 * followed: the addresses are made from the numbers.
 */
internal fun parseFutaboardSearch(html: String, board: String): List<FutabaServerSearchResult> {
    val heading = html.indexOf(RESULT_HEADING_END)
    check(heading >= 0) { UNREADABLE }
    val found = mutableListOf<FutabaServerSearchResult>()
    var at = html.indexOf(THREAD_HEADING, heading)
    val anyThread = at >= 0
    while (at >= 0 && found.size < MAX_FOUND) {
        val next = html.indexOf(THREAD_HEADING, at + THREAD_HEADING.length)
        val section = html.substring(at + THREAD_HEADING.length, if (next < 0) html.length else next)
        numberAt(section, 0)?.let { threadId -> postsOf(section, threadId, board, found) }
        at = next
    }
    check(!anyThread || found.isNotEmpty()) { UNREADABLE }
    return found
}

private fun postsOf(section: String, threadId: String, board: String, found: MutableList<FutabaServerSearchResult>) {
    var number = section.indexOf(POST_NUMBER)
    var headFrom = 0
    while (number >= 0 && found.size < MAX_FOUND) {
        val next = section.indexOf(POST_NUMBER, number + POST_NUMBER.length)
        val end = if (next < 0) section.length else next
        val bodyStart = section.indexOf(BODY_START, number).takeIf { it in 0 until end }
        val bodyEnd = bodyStart?.let { section.indexOf(BODY_END, it) }?.takeIf { it in 0 until end }
        val postId = numberAt(section, number + POST_NUMBER.length)
        if (postId != null && bodyStart != null && bodyEnd != null) {
            found += FutabaServerSearchResult.of(
                threadId = threadId, threadUrl = "${board}res/$threadId.htm", postId = postId, isOpeningPost = postId == threadId,
                text = messageHtmlToPlainText(section.substring(bodyStart + BODY_START.length, bodyEnd)).cutText(4000),
                // The last one before the number: a name may look like a date.
                date = dateRegex.lastIn(section.substring(headFrom, number)).orEmpty(),
                pictureUrl = thumbnailRegex.find(section.substring(number, bodyStart))?.groupValues?.get(1)?.let { board + it }
            )
        }
        headFrom = bodyEnd ?: end
        number = next
    }
}

private fun Regex.lastIn(text: String): String? {
    var last: String? = null
    var from = 0
    while (from <= text.length) {
        val match = find(text, from) ?: break
        last = match.value
        from = match.range.last + 1
    }
    return last
}

/** The post number written at [start], or null. */
private fun numberAt(text: String, start: Int): String? {
    var end = start
    while (end < text.length && text[end] in '0'..'9' && end - start < 20) end++
    return text.substring(start, end).takeIf { it.isNotEmpty() && it.toLongOrNull()?.let { n -> n > 0 } == true }
}
