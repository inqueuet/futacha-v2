@file:MustUseReturnValues

package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.util.cutText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.time.Instant

/*
 * Several あいもげ boards read as one (`/catalog-mix`, `/search-mix`, `/archive-mix`; reads only). The boards are always
 * the ones the person registered and are always named: without `b` the server answers with every board it has.
 */

/** The orders of `/catalog-mix`, with the words the screen shows. */
internal enum class AimogeMixSort(val wire: String, val label: String) {
    BUMP("bump", "更新順"), NEW("new", "新しい順"), OLD("old", "古い順"), REPLIES("replies", "レス順"),
    MOMENTUM("momentum", "勢い順"), SOUDANE("soudane", "そうだね順"), RANDOM("random", "ランダム")
}

/** One row of the window: a live thread, a post that was found, or an archived thread. */
internal data class AimogeMixRow(
    val key: String,
    val slug: String,
    val threadId: String,
    val threadUrl: String,
    val text: String,
    val thumbnailUrl: String?,
    val replyCount: Int?,
    /** The number of the found post in its thread; null when the row is a whole thread. */
    val postSeq: Int? = null,
    val archivedAt: Instant? = null,
    /** When the archive drops it; null when it is kept or not known. */
    val expiresAt: Instant? = null,
    val archived: Boolean = false
) {
    /** The whole thread as one HTML page, and all its pictures; the server answers both as downloads, without the app's headers. */
    val htmlUrl: String get() = "$AIMOGE_API_BASE/archive/$slug/threads/$threadId/snapshot.html"
    val picturesUrl: String get() = "$AIMOGE_API_BASE/archive/$slug/threads/$threadId/images.zip"
}

/** A page: its rows, whether another follows, and (the archive only) the room taken. */
internal data class AimogeMixPage(val rows: List<AimogeMixRow>, val hasNext: Boolean, val storage: AimogeArchiveStorage? = null)

/** How much of its room the archive takes. */
@Serializable
internal data class AimogeArchiveStorage(val usedBytes: Long? = null, val limitBytes: Long? = null)

@Serializable
private data class MixCatalogDto(val threads: List<MixThreadDto> = emptyList(), val pagination: MixPaginationDto = MixPaginationDto())

@Serializable
private data class MixPaginationDto(val page: Int = 1, val hasNextPage: Boolean = false, val totalPages: Int = 0)

@Serializable
private data class MixThreadDto(val id: String = "", val b: String = "", val opPost: MixPostDto? = null, val replyCount: Int = 0, val tags: List<AimogeTagDto> = emptyList())

@Serializable
private data class MixPostDto(
    val id: String = "", val threadId: String = "", val b: String = "", val seq: Int? = null, val status: String? = null,
    val body: String? = null, val attachment: MixAttachmentDto? = null, val news: JsonElement? = null
)

@Serializable
private data class MixAttachmentDto(val thumbnailUrl: String? = null)

@Serializable
private data class MixSearchDto(val posts: List<MixPostDto> = emptyList())

@Serializable
private data class MixArchiveDto(
    val threads: List<MixArchivedDto> = emptyList(), val pagination: MixPaginationDto = MixPaginationDto(), val storage: AimogeArchiveStorage? = null
)

@Serializable
private data class MixArchivedDto(
    val threadId: String = "", val b: String = "", val opExcerpt: String? = null, val thumbnailUrl: String? = null, val opPreviewUrl: String? = null,
    val replyCount: Int = 0, val archivedAt: String? = null, val expiresAt: String? = null, val isPermanent: Boolean = false,
    val tags: List<AimogeTagDto> = emptyList(), val news: JsonElement? = null
)

private val mixJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; explicitNulls = false }
private val slugShape = Regex("[a-z0-9](?:[a-z0-9-]{0,30}[a-z0-9])?")
private val threadIdShape = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

private fun https(url: String?): String? = url?.takeIf { it.startsWith("https://") }
private fun instant(text: String?): Instant? = text?.let { runCatching { Instant.parse(it) }.getOrNull() }

/** The thread's address, or null when the answer names no board of [slugs] or no thread id. */
private fun addressOf(slugs: Set<String>, slug: String, threadId: String): String? =
    if (slug in slugs && slugShape.matches(slug) && threadIdShape.matches(threadId)) "https://nijiurachan.net/b/$slug/thread/$threadId" else null

private fun titleOf(body: String?, tags: List<AimogeTagDto>): String {
    val title = aimogeThreadTitle(body).orEmpty().ifEmpty { "(本文なし)" }.cutText(200)
    return if (tags.any { it.name.equals("R18", ignoreCase = true) }) AIMOGE_R18_MARK + title else title
}

/** The rows of a `/catalog-mix` answer. A thread of a board that was not asked for is dropped. */
internal fun parseAimogeCatalogMix(body: String, slugs: Set<String>): AimogeMixPage {
    val dto = mixJson.decodeFromString(MixCatalogDto.serializer(), body)
    return AimogeMixPage(dto.threads.mapNotNull { thread ->
        val url = addressOf(slugs, thread.b, thread.id) ?: return@mapNotNull null
        AimogeMixRow(thread.id, thread.b, thread.id, url, titleOf(thread.opPost?.body, thread.tags),
            https(thread.opPost?.attachment?.thumbnailUrl) ?: aimogeNewsPreviewUrl(thread.b, thread.opPost?.news), thread.replyCount.coerceAtLeast(0))
    }.distinctBy { it.key }, dto.pagination.hasNextPage)
}

/** The posts of a `/search-mix` answer, as the server orders them. Only public ones are shown. */
internal fun parseAimogeSearchMix(body: String, slugs: Set<String>): AimogeMixPage =
    AimogeMixPage(mixJson.decodeFromString(MixSearchDto.serializer(), body).posts.mapNotNull { post ->
        if (post.status != null && post.status != "public") return@mapNotNull null
        val url = addressOf(slugs, post.b, post.threadId) ?: return@mapNotNull null
        AimogeMixRow(post.id.ifEmpty { "${post.threadId}-${post.seq}" }, post.b, post.threadId, url,
            aimogeTextLeavingTheScreen(post.body.orEmpty()).trim().cutText(1000),
            https(post.attachment?.thumbnailUrl) ?: aimogeNewsPreviewUrl(post.b, post.news), replyCount = null, postSeq = post.seq)
    }.distinctBy { it.key }, hasNext = false)

/** The archived threads of an `/archive-mix` answer. */
internal fun parseAimogeArchiveMix(body: String, slugs: Set<String>): AimogeMixPage {
    val dto = mixJson.decodeFromString(MixArchiveDto.serializer(), body)
    return AimogeMixPage(dto.threads.mapNotNull { thread ->
        val url = addressOf(slugs, thread.b, thread.threadId) ?: return@mapNotNull null
        AimogeMixRow(thread.threadId, thread.b, thread.threadId, url, titleOf(thread.opExcerpt, thread.tags),
            https(thread.thumbnailUrl) ?: https(thread.opPreviewUrl) ?: aimogeNewsPreviewUrl(thread.b, thread.news), thread.replyCount.coerceAtLeast(0),
            archivedAt = instant(thread.archivedAt), expiresAt = if (thread.isPermanent) null else instant(thread.expiresAt), archived = true)
    }.distinctBy { it.key }, dto.pagination.page < dto.pagination.totalPages, dto.storage)
}

internal fun parseAimogeArchiveStorage(body: String): AimogeArchiveStorage = mixJson.decodeFromString(AimogeArchiveStorage.serializer(), body)

/** 「過去ログの容量：140.1GB / 5.4TB（2.6%）」. */
internal fun aimogeArchiveStorageLabel(storage: AimogeArchiveStorage?): String {
    val used = storage?.usedBytes?.takeIf { it >= 0 } ?: return "過去ログの容量は分かりません"
    val limit = storage.limitBytes?.takeIf { it > 0 } ?: return "過去ログの容量：${bytesLabel(used)}"
    return "過去ログの容量：${bytesLabel(used)} / ${bytesLabel(limit)}（${tenths(used.toDouble() / limit * 100)}%）"
}

private fun tenths(value: Double): String {
    val whole = kotlin.math.round(value * 10).toLong()
    return "${whole / 10}.${whole % 10}"
}

private fun bytesLabel(bytes: Long): String {
    var value = bytes.toDouble()
    var unit = 0
    val units = listOf("B", "KB", "MB", "GB", "TB")
    // From 999.95 on, one tenth would round up to the next unit.
    while (value >= 999.95 && unit < units.lastIndex) { value /= 1000; unit++ }
    return if (unit == 0) "${bytes}B" else tenths(value) + units[unit]
}

/** What the window asks for. [query] is trimmed; empty is allowed for the archive only. */
internal sealed interface AimogeMixAsk {
    val query: String get() = ""
    data class Catalog(val sort: AimogeMixSort, val seed: Long? = null) : AimogeMixAsk
    data class Search(override val query: String, val opOnly: Boolean) : AimogeMixAsk
    data class Archive(override val query: String, val opOnly: Boolean) : AimogeMixAsk
}

internal const val AIMOGE_MIX_PAGE = 50

/** Reads page [page] of [ask] for the boards [slugs] over the shared port, off the main thread. */
internal suspend fun fetchAimogeMix(slugs: List<String>, ask: AimogeMixAsk, page: Int): AimogeMixPage =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        val api = AimogeApi(AimogeSharedClient.http())
        val asked = slugs.toSet()
        require(ask.query.length <= AIMOGE_SEARCH_QUERY_MAX_CHARS) { "検索語は${AIMOGE_SEARCH_QUERY_MAX_CHARS}字までです" }
        when (ask) {
            is AimogeMixAsk.Catalog -> parseAimogeCatalogMix(api.catalogMix(slugs, ask.sort.wire, page, AIMOGE_MIX_PAGE, ask.seed.takeIf { ask.sort == AimogeMixSort.RANDOM }), asked)
            is AimogeMixAsk.Search -> parseAimogeSearchMix(api.searchMix(slugs, ask.query, ask.opOnly), asked)
            is AimogeMixAsk.Archive -> parseAimogeArchiveMix(api.archiveMix(slugs, page, AIMOGE_MIX_PAGE, ask.query.ifEmpty { null }, ask.opOnly), asked)
        }
    }
