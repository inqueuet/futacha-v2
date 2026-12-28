package com.valoser.futacha.shared.network.futaboard

import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.datetime.TimeZone
import com.valoser.futacha.shared.site.largeThumbnailUrl
import com.valoser.futacha.shared.model.ThumbnailSize
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import com.valoser.futacha.shared.site.FUTABOARD_ORIGIN
import com.valoser.futacha.shared.site.futaboardBoardNameOf
import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.text.replaceEach
import com.valoser.futacha.shared.util.cutText
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * ふたボード's JSON API (`/{board}/api.php?mode=json`, the site's own notes at /readme.html). `res` holds the rows by their
 * number, in the order they are shown; the catalog's rows are threads and a thread's are its posts. Numbers come as
 * numbers or as text, an empty map as `{}` or (PHP's empty array) `[]`: both are read. Picture addresses are written with
 * http and are raised to https; an address on another host is not taken.
 */

internal const val FUTABOARD_UNREADABLE_MESSAGE = "ふたボードの応答を読めませんでした"
internal const val FUTABOARD_THREAD_GONE_MESSAGE = "スレッドが見つかりません (404)"

private const val HTTP_NOT_FOUND = 404
private const val MILLIS_PER_HOUR = 3_600_000.0
private val futaboardJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** The quote lines of a post: ふたボード marks them with a class, the app's screens know Futaba's colour. */
private val quoteSpanRegex = Regex("<span class=[\"']?s3[\"']?>([^<]*)</span>", RegexOption.IGNORE_CASE)
private val posterIdRegex = Regex("ID:[^ <]+")

/** What the API says of a thread that is gone (「Thread DAT not found.」): the whole of the text, not a part of some error. */
private val threadGoneRegex = Regex("Thread[A-Za-z ]* not found\\.?", RegexOption.IGNORE_CASE)

private fun futaboardRoot(body: String): JsonObject = try {
    futaboardJson.parseToJsonElement(body) as? JsonObject ?: throw NetworkException(FUTABOARD_UNREADABLE_MESSAGE)
} catch (e: SerializationException) {
    throw NetworkException(FUTABOARD_UNREADABLE_MESSAGE, cause = e)
}

private fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.number(name: String): Long? = text(name).toLongOrNull()
private fun JsonObject.positive(name: String): Int? = number(name)?.takeIf { it in 1..Int.MAX_VALUE }?.toInt()

/** The rows of `res`; an answer without it is not one of the API's. */
private fun JsonObject.rows(): List<Pair<String, JsonObject>> {
    val rows = this["res"] ?: throw NetworkException(FUTABOARD_UNREADABLE_MESSAGE)
    return (rows as? JsonObject).orEmpty().mapNotNull { (number, row) ->
        if (number.isNotEmpty() && number.all { it in '0'..'9' } && row is JsonObject) number to row else null
    }
}

private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()

/** A picture's address over https on ふたボード itself, or null. */
private fun futaboardMediaUrl(raw: String): String? {
    val value = raw.trim()
    val absolute = when {
        value.isEmpty() -> return null
        value.startsWith("http://", ignoreCase = true) -> "https://" + value.substring("http://".length)
        value.startsWith("//") -> "https:$value"
        value.startsWith("/") -> FUTABOARD_ORIGIN + value
        else -> value
    }
    return absolute.takeIf(::isFutaboardUrl)
}

private fun plainText(html: String): String = messageHtmlToPlainText(html).trim()

/** The board's catalog in the order of [mode]; [boardUrl] is the canonical board address. */
internal fun decodeFutaboardCatalog(body: String, boardUrl: String, mode: CatalogMode, nowMillis: Long): CatalogPageContent {
    val rows = futaboardRoot(body).rows()
    val madeAt = HashMap<String, Long>()
    val items = rows.map { (number, row) ->
        row.number("tim")?.takeIf { it > 0 }?.let { madeAt[number] = it }
        // `srcw`/`srch` are the original's size; `w`/`h` that of the 50px picture, which keeps the shape only roughly.
        val thumbnailSize = ThumbnailSize.ofOriginal(row.positive("srcw"), row.positive("srch"))
            ?: ThumbnailSize.ofThumbnail(row.positive("w"), row.positive("h"))
        CatalogItem(
            id = number,
            threadUrl = "${boardUrl}res/$number.htm",
            title = plainText(row.text("com")).lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                ?: plainText(row.text("sub")).ifEmpty { null },
            thumbnailUrl = futaboardMediaUrl(row.text("thumb"))?.let(::largeThumbnailUrl),
            // Empty in the catalog's rows: the original is named only by the thread.
            fullImageUrl = futaboardMediaUrl(row.text("src")),
            thumbnailWidth = thumbnailSize?.width,
            thumbnailHeight = thumbnailSize?.height,
            replyCount = row.number("rsc")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
        )
    }
    return CatalogPageContent(futaboardCatalogOrder(items, madeAt, mode, nowMillis), threadCreatedAtEpochMillis = madeAt)
}

/** The site gives one order; the others are made here. It has no order by そうだね, so that one is the site's own. */
private fun futaboardCatalogOrder(
    items: List<CatalogItem>, madeAt: Map<String, Long>, mode: CatalogMode, nowMillis: Long
): List<CatalogItem> {
    fun momentum(item: CatalogItem): Double {
        val made = madeAt[item.id] ?: return 0.0
        return item.replyCount / ((nowMillis - made).coerceAtLeast(1L) / MILLIS_PER_HOUR)
    }
    return when (mode) {
        CatalogMode.Catalog, CatalogMode.WatchWords, CatalogMode.So -> items
        CatalogMode.New -> items.sortedByDescending { it.id.toLongOrNull() ?: 0L }
        CatalogMode.Old -> items.sortedBy { it.id.toLongOrNull() ?: 0L }
        CatalogMode.Many -> items.sortedByDescending { it.replyCount }
        CatalogMode.Few -> items.sortedBy { it.replyCount }
        CatalogMode.Momentum -> items.sortedByDescending(::momentum)
    }
}

/**
 * The thread [threadId] of [boardUrl]. The API answers 200 for a thread that is gone, with `error` and no rows: that is a
 * [NetworkException] with status 404, as Futaba's own answer is, so every screen tells it as a fallen thread. An error it
 * does not name so, or an answer without the thread's own first post, tells nothing about the thread.
 */
internal fun decodeFutaboardThread(body: String, boardUrl: String, threadId: String): ThreadPage {
    val root = futaboardRoot(body)
    val rows = root.rows()
    if (rows.isEmpty()) {
        val error = root.text("error")
        if (threadGoneRegex.matches(error.trim())) throw NetworkException(FUTABOARD_THREAD_GONE_MESSAGE, statusCode = HTTP_NOT_FOUND)
        throw NetworkException(if (error.isBlank()) FUTABOARD_UNREADABLE_MESSAGE else "$FUTABOARD_UNREADABLE_MESSAGE: ${error.cutText(MAX_ERROR_CHARS)}")
    }
    if (rows.first().first != threadId) throw NetworkException(FUTABOARD_UNREADABLE_MESSAGE)
    val votes = root["sd"] as? JsonObject
    val votesShown = root.number("dispsod") != 0L
    val posts = rows.mapIndexed { index, (number, row) ->
        futaboardPost(number, row, index, if (votesShown) votes?.number(number) ?: 0L else null)
    }
    return ThreadPage(
        threadId = threadId,
        boardTitle = futaboardBoardNameOf(boardUrl),
        expiresAtLabel = futaboardExpiryLabel(root),
        deletedNotice = null,
        posts = ThreadHtmlParserCore.rebuildReferences(posts),
    )
}

private const val MAX_ERROR_CHARS = 160
private val siteTimeZone = TimeZone.of("Asia/Tokyo")

/**
 * When the thread goes, as the site's own page writes it (「2040年08月08日13:08頃消えます」). `die` has only the day of the
 * month (「08日13:08」), enough on Futaba, where a thread lives for days; here it lives for years, and read so it seemed to
 * go this week. `dielong` is the whole time; without a readable one, what `die` says is told.
 */
private fun futaboardExpiryLabel(root: JsonObject): String? {
    val whole = runCatching { DateTimeComponents.Formats.RFC_1123.parse(root.text("dielong").trim()).toInstantUsingOffset() }.getOrNull()
        ?.toLocalDateTime(siteTimeZone)
    fun two(number: Int) = number.toString().padStart(2, '0')
    val time = if (whole == null) root.text("die").trim().ifEmpty { null }
        else "${whole.year}年${two(whole.month.ordinal + 1)}月${two(whole.day)}日${two(whole.hour)}:${two(whole.minute)}"
    return time?.let { "${it}頃消えます" }
}

private fun futaboardPost(number: String, row: JsonObject, index: Int, votes: Long?): Post {
    val html = quoteSpanRegex.replaceEach(row.text("com")) { "<font color=\"#789922\">${it.groupValues[1]}</font>" }.trim()
    val shownAt = plainText(row.text("now"))
    val hasFile = row.text("ext").isNotBlank()
    // Here `w`/`h` are the original's size (the catalog's are its thumbnail's).
    val thumbnailSize = if (hasFile) ThumbnailSize.ofOriginal(row.positive("w"), row.positive("h")) else null
    return Post(
        id = number,
        // `rsc` counts from 1, the first post included; the app counts the first post as 0, as Futaba's pages do.
        order = row.number("rsc")?.takeIf { it in 1..Int.MAX_VALUE }?.let { (it - 1).toInt() } ?: index,
        author = plainText(row.text("name")).ifEmpty { null },
        subject = plainText(row.text("sub")).ifEmpty { null },
        timestamp = shownAt,
        posterId = posterIdRegex.find(shownAt)?.value,
        messageHtml = html,
        imageUrl = if (hasFile) futaboardMediaUrl(row.text("src")) else null,
        thumbnailUrl = if (hasFile) futaboardMediaUrl(row.text("thumb")) else null,
        saidaneLabel = votes?.let { if (it > 0) "そうだねx$it" else "+" },
        isDeleted = ThreadHtmlParserCore.isRemovalNotice(html),
        mail = plainText(row.text("email")).ifEmpty { null },
        thumbnailWidth = thumbnailSize?.width,
        thumbnailHeight = thumbnailSize?.height,
        imageFileSizeBytes = if (hasFile) row.number("fsize")?.takeIf { it > 0 } else null,
    )
}
