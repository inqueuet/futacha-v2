package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.withSilenceLimit
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpHeaders
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

/** The site's own read-only search (the same mode=search endpoint as its search form), not a post. */
internal fun futabaServerSearchBase(boardUrl: String): String? =
    if (com.valoser.futacha.shared.site.aimogeBoardShapeOf(boardUrl) != null) null
    else canonicalizeBoardUrl(boardUrl)?.trimEnd('/')

/** The あいもげ board slug whose post search the menu offers, or null (not あいもげ, or あいもげ is off in this build). */
internal fun aimogePostSearchSlug(boardUrl: String): String? {
    if (!com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled) return null
    return com.valoser.futacha.shared.site.aimogeBoardShapeOf(boardUrl)?.trimEnd('/')?.substringAfterLast('/')
}

/** The name of the board's post search in the 4 modes' menus, or null when the board has none. */
internal fun serverPostSearchTitle(boardUrl: String): String? = when {
    aimogePostSearchSlug(boardUrl) != null -> "あいもげのレス検索"
    futabaServerSearchBase(boardUrl) != null -> "ふたばのレス検索"
    else -> null
}

internal fun futabaServerSearchUrl(boardUrl: String, query: String): String {
    val base = requireNotNull(futabaServerSearchBase(boardUrl)) { "ふたばの板を選んでください" }
    val word = query.trim()
    require(word.isNotEmpty() && word.length <= 200) { "検索語は1〜200字で入力してください" }
    val encoded = TextEncoding.encodeToShiftJis(word).joinToString("") { "%" + (it.toInt() and 255).toString(16).padStart(2, '0') }
    return "$base/futaba.php?mode=search&keyword=$encoded"
}

internal data class FutabaServerSearchResult(val thread: CatalogItem, val postId: String, val text: String, val date: String)

internal suspend fun searchFutabaPosts(client: FutachaHttp, boardUrl: String, query: String): List<FutabaServerSearchResult> = withSilenceLimit(20_000) {
    val url = withContext(AppDispatchers.parsing) { futabaServerSearchUrl(boardUrl, query) }
    client.execute(HttpRequestSpec(
        HttpMethodName.GET,
        url,
        headers = listOf(HttpHeaders.Referrer to requireNotNull(futabaServerSearchBase(boardUrl)) + "/futaba.htm"),
    )) { response ->
        check(response.status in 200..299) { "検索できませんでした（HTTP ${response.status}）" }
        val html = readBoundedHttpResponseText(response, BodyStatuses.SuccessOnly, 2 * 1024 * 1024)
        withContext(AppDispatchers.parsing) { parseFutabaServerSearch(html, boardUrl) }
    }
}

/** Extract only JSON, never execute the page's scripts or follow response-provided links. */
internal fun parseFutabaServerSearch(html: String, boardUrl: String): List<FutabaServerSearchResult> {
    val base = requireNotNull(futabaServerSearchBase(boardUrl))
    val assignment = Regex("""(?<![A-Za-z0-9_])var[${REGEX_SPACE}]+ret[${REGEX_SPACE}]*=[${REGEX_SPACE}]*""").find(html) ?: error("検索結果を読み取れませんでした")
    val start = assignment.range.last + 1
    check(html.getOrNull(start) == '{') { "検索結果を読み取れませんでした" }
    var depth = 0
    var quoted = false
    var escaped = false
    var end = -1
    for (i in start until html.length) {
        val ch = html[i]
        if (quoted) {
            if (escaped) escaped = false else if (ch == '\\') escaped = true else if (ch == '"') quoted = false
        } else when (ch) {
            '"' -> quoted = true
            '{' -> depth++
            '}' -> { depth--; if (depth == 0) { end = i + 1; break } }
        }
    }
    check(end > start) { "検索結果を読み取れませんでした" }
    val json = Json.parseToJsonElement(html.substring(start, end)).jsonObject
    val entries = json["res"]
    if (entries == null || entries == JsonNull || entries is JsonArray && entries.isEmpty()) {
        check(html.contains("searchResult")) { "検索結果を読み取れませんでした" }
        return emptyList()
    }
    val rows = entries as? JsonObject ?: error("検索結果を読み取れませんでした")
    return rows.entries.asSequence().filter { it.key.toLongOrNull()?.let { n -> n > 0 } == true }.take(500).mapNotNull { (no, value) ->
        val row = value as? JsonObject ?: return@mapNotNull null
        val threadId = (row["resto"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }?.toString() ?: no
        val text = messageHtmlToPlainText((row["com"] as? JsonPrimitive)?.contentOrNull.orEmpty()).cutText(4000)
        FutabaServerSearchResult(
            CatalogItem(id = threadId, title = text.cutText(100), threadUrl = "$base/res/$threadId.htm", thumbnailUrl = null,
                fullImageUrl = null, replyCount = 0),
            no, text, messageHtmlToPlainText((row["now"] as? JsonPrimitive)?.contentOrNull.orEmpty()).cutText(100)
        )
    }.toList()
}
