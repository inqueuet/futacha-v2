package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.isSuccess
import com.valoser.futacha.shared.site.isOfAnotherSiteThanFutaba
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.buildInqueuetArchiveThreadUrlFromUrl
import com.valoser.futacha.shared.network.readBoundedHttpResponseBytes
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.classic.normalizeCompatArchiveApuViewLabelHtml

private const val TOSHIAKI_ARCHIVE_MAX_HTML_BYTES = 20 * 1024 * 1024

private data class ToshiakiArchiveResponse(
    val body: String,
    val contentPath: String?,
    val redirectPath: String?
)

private val ftbucketContentLinkRegex = Regex(
    """(?iu)href[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"]([^'\"]*cont/[^'\"]+/index\.htm(?:[?#][^'\"]*)?)['\"]"""
)

/**
 * Some archive HTML adds a viewer-only `[見る]` suffix to an あぷ／あぷ小
 * filename. The reference app presents only the filename. Restrict the trim
 * to a media filename at the end of an anchor label (or text line) so normal
 * prose and unrelated links containing the same word are untouched.
 */
internal fun normalizeCompatArchiveApuViewLabels(page: ThreadPage): ThreadPage = page.copy(
    posts = page.posts.map { post ->
        post.copy(
            messageHtml = normalizeCompatArchiveApuViewLabelHtml(post.messageHtml)
        )
    }
)

/**
 * Archive candidates are intentionally ordered from the self-hosted archive to
 * the public mirrors.  A mirror is only contacted when the live response is
 * incomplete or unavailable.
 */
internal fun buildCompatArchiveThreadCandidates(sourceUrl: String): List<String> = buildList {
    // The external archives are Futaba's: a thread of another site is never looked up there (AM-B4).
    if (isOfAnotherSiteThanFutaba(sourceUrl)) return@buildList
    buildInqueuetArchiveThreadUrlFromUrl(sourceUrl)?.let(::add)
    add(buildCompatFtbucketUrl(sourceUrl))
    buildCompatForestUrl(sourceUrl)?.let(::add)
    buildCompatFutapoUrl(sourceUrl)?.let(::add)
}.distinct()

/** An archive answered with [status] instead of a page. */
internal class ArchiveHttpStatusException(val status: Int) : IllegalStateException("HTTP $status")

/**
 * Fetches an archive URL and parses the resulting Futaba-compatible HTML.
 * FTBucket needs one extra request: the public endpoint first returns a
 * download page and then points at cont/.../index.htm.
 */
internal suspend fun fetchCompatArchiveThreadPage(
    httpClient: FutachaHttp,
    archiveUrl: String
): ThreadPage {
    var currentUrl = archiveUrl
    repeat(3) {
        // Reading a large archive response can allocate tens of megabytes. Keep both the
        // network/body read and the decode/regex work away from the Compose Main dispatcher.
        val archiveResponse = withContext(AppDispatchers.io) {
            // Streamed: get() buffered the whole (up to tens of MiB) page before the
            // bounded reader could apply its size limit and read timeout.
            val (bytes, contentType) = httpClient.get(currentUrl) { response ->
                if (!response.isSuccess) throw ArchiveHttpStatusException(response.status)
                val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                require(contentLength == null || contentLength <= TOSHIAKI_ARCHIVE_MAX_HTML_BYTES) {
                    "アーカイブ本文が大きすぎます"
                }
                readBoundedHttpResponseBytes(response, BodyStatuses.SuccessOnly, TOSHIAKI_ARCHIVE_MAX_HTML_BYTES) to
                    response.headers[HttpHeaders.ContentType]
            }
            withContext(AppDispatchers.parsing) {
                val body = TextEncoding.decodeToString(bytes, contentType)
                ToshiakiArchiveResponse(
                    body = body,
                    contentPath = if (Url(currentUrl).host == "dev2.ftbucket.info" &&
                        !Url(currentUrl).encodedPath.contains("/cont/")) {
                        ftbucketContentLinkRegex.find(body)?.groupValues?.getOrNull(1)
                    } else null,
                    redirectPath = extractArchiveMetaRefresh(body)
                )
            }
        }

        val contentPath = archiveResponse.contentPath
        if (contentPath != null) {
            currentUrl = resolveCompatArchiveRelativeUrl(currentUrl, contentPath)
            return@repeat
        }

        // Compare the resolved target: a page that refreshes to itself through a
        // relative path ("./", "index.htm") is content, not a redirect.
        val redirectUrl = archiveResponse.redirectPath
            ?.let { resolveCompatArchiveRelativeUrl(currentUrl, it) }
        if (redirectUrl != null && !isSameCompatArchiveUrl(redirectUrl, currentUrl)) {
            currentUrl = redirectUrl
            return@repeat
        }

        val parserBaseUrl = currentUrl.substringBeforeLast('/').trimEnd('/')
        val parserBody = withContext(AppDispatchers.parsing) {
            // Every archive page may keep the original Futaba canonical link, but its
            // relative img/thumb files live beside the archive capture (FTBucket, ふたポ,
            // ふたばフォレスト, inqueuet). Remove that canonical override so media stays
            // in the archive instead of pointing at the fallen original (may 1449174385).
            val withoutCanonical = stripCompatArchiveCanonicalLink(archiveResponse.body)
            if (Url(currentUrl).host == "futabaforest.net") {
                normalizeForestThreadHtml(withoutCanonical)
            } else {
                withoutCanonical
            }
        }
        val page = withContext(AppDispatchers.parsing) {
            normalizeCompatArchiveMedia(normalizeCompatArchiveApuViewLabels(
                ThreadHtmlParserCore.parseThread(parserBody, parserBaseUrl)
            ))
        }
        require(page.posts.isNotEmpty()) { "アーカイブ本文にレスがありません" }
        return page
    }
    error("アーカイブ本文のリンクを解決できませんでした")
}

private val toshiakiArchiveCanonicalLinkRegex =
    Regex("""(?ius)<link(?![A-Za-z0-9_])[^>]{0,1000}(?<![A-Za-z0-9_])rel[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"]canonical['\"][^>]{0,1000}>""")

/** Removes the canonical link so relative media resolves against the archive page. */
internal fun stripCompatArchiveCanonicalLink(html: String): String =
    html.replace(toshiakiArchiveCanonicalLinkRegex, "")

private fun Post.fillMissingMediaFrom(other: Post): Post {
    // A post the live board marks deleted lost its picture on purpose.
    if (isDeleted) return this
    if (imageUrl != null || other.imageUrl == null) {
        return if (imageUrl != null && thumbnailUrl == null && other.thumbnailUrl != null &&
            other.imageUrl == imageUrl) copy(thumbnailUrl = other.thumbnailUrl) else this
    }
    return copy(
        imageUrl = other.imageUrl,
        thumbnailUrl = thumbnailUrl ?: other.thumbnailUrl,
        thumbnailWidth = thumbnailWidth ?: other.thumbnailWidth,
        thumbnailHeight = thumbnailHeight ?: other.thumbnailHeight,
        imageFileSizeBytes = imageFileSizeBytes ?: other.imageFileSizeBytes
    )
}

/**
 * Merges a live/cache page with archive pages by post ID.  The live copy wins
 * for duplicate IDs, while archive-only responses fill gaps after a truncated
 * cache or a dead-thread response.  This keeps edits/deletion flags from an
 * active board response authoritative.
 */
internal fun mergeCompatThreadPages(
    primary: ThreadPage,
    supplements: List<ThreadPage>
): ThreadPage {
    if (supplements.isEmpty()) return primary

    val mergedById = LinkedHashMap<String, Post>()
    supplements.asSequence().flatMap { it.posts.asSequence() }.forEach { post ->
        if (!mergedById.containsKey(post.id)) mergedById[post.id] = post
    }
    primary.posts.forEach { post ->
        // The primary copy wins, but a local copy saved without its picture (thumbnail
        // failed, offline save) takes the archive's picture instead of losing it.
        val supplement = mergedById[post.id]
        mergedById[post.id] = if (supplement != null) post.fillMissingMediaFrom(supplement) else post
    }

    val mergedPosts = toshiakiThreadPostsInOrder(mergedById.values)
    // The page is whole only when a complete copy holds every post the primary has: an older complete copy (its end before
    // the primary's) fills nothing after its end. Before, any complete copy took the truncation away with no post added,
    // and a full save was then taken as replaceable by it.
    val primaryIds = primary.posts.mapTo(HashSet()) { it.id }
    val wholeBy = supplements.any { page -> !page.isTruncated && page.posts.mapTo(HashSet()) { it.id }.containsAll(primaryIds) }
    val added = mergedPosts.size > primary.posts.size
    return primary.copy(
        boardTitle = primary.boardTitle ?: supplements.firstNotNullOfOrNull { it.boardTitle },
        expiresAtLabel = primary.expiresAtLabel ?: supplements.firstNotNullOfOrNull { it.expiresAtLabel },
        deletedNotice = primary.deletedNotice ?: supplements.firstNotNullOfOrNull { it.deletedNotice },
        // Quotes between posts that meet only here are found again over the whole list (as a full read finds them).
        posts = if (added) ThreadHtmlParserCore.rebuildReferences(mergedPosts) else mergedPosts,
        isTruncated = if (wholeBy) false else primary.isTruncated,
        truncationReason = if (wholeBy) null else primary.truncationReason,
        quoteReferencesComplete = if (added) true else primary.quoteReferencesComplete
    )
}

/**
 * Posts of one thread in the thread's order. Futaba's numbers rise with every post, so when every post has a number they
 * decide it; otherwise (あいもげ's ids) the position each page gave, then the order the posts came in. Before, a post
 * without a position went after every other one (123, 125, 124).
 */
internal fun toshiakiThreadPostsInOrder(posts: Collection<Post>): List<Post> {
    val numbered = posts.all { it.id.toLongOrNull() != null }
    return if (numbered) posts.sortedBy { it.id.toLong() }
    else posts.withIndex().sortedWith(compareBy<IndexedValue<Post>> { it.value.order ?: Int.MAX_VALUE }.thenBy { it.index }).map { it.value }
}

private fun isSameCompatArchiveUrl(first: String, second: String): Boolean {
    val a = runCatching { Url(first) }.getOrNull() ?: return first == second
    val b = runCatching { Url(second) }.getOrNull() ?: return first == second
    return a.protocol == b.protocol &&
        a.host.equals(b.host, ignoreCase = true) &&
        a.port == b.port &&
        normalizeCompatArchiveDotSegments(a.encodedPath) == normalizeCompatArchiveDotSegments(b.encodedPath) &&
        a.encodedQuery == b.encodedQuery
}

private fun normalizeCompatArchiveDotSegments(path: String): String {
    var normalized = path.ifEmpty { "/" }
    while (normalized.contains("/./")) normalized = normalized.replace("/./", "/")
    if (normalized.endsWith("/.")) normalized = normalized.dropLast(1)
    return normalized
}

internal fun resolveCompatArchiveRelativeUrl(baseUrl: String, rawPath: String): String {
    val base = Url(baseUrl)
    require(base.protocol.name == "http" || base.protocol.name == "https") {
        "アーカイブURLの形式が不正です"
    }
    if (rawPath.startsWith("http://") || rawPath.startsWith("https://")) {
        val target = Url(rawPath)
        require(
            target.protocol == base.protocol &&
                target.host.equals(base.host, ignoreCase = true) &&
                target.port == base.port
        ) {
            "アーカイブ応答が別の接続先を指しています"
        }
        return rawPath
    }
    val origin = buildString {
        append(base.protocol.name)
        append("://")
        append(base.host)
        if (base.port != base.protocol.defaultPort) append(":").append(base.port)
    }
    if (rawPath.startsWith("/")) return origin + rawPath
    val directory = base.encodedPath.substringBeforeLast('/', "").trim('/')
    return origin + "/" + listOf(directory, rawPath).filter(String::isNotBlank).joinToString("/")
}
