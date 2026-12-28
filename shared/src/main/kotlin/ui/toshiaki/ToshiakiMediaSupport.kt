@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.site.smallThumbnailUrl
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.util.withinTimeFromTheCall
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.imageSignatureOf
import com.valoser.futacha.shared.util.ImageSignature
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.get
import com.valoser.futacha.shared.network.http.isSuccess
import com.valoser.futacha.shared.site.isAimogeNewsBoard
import com.valoser.futacha.shared.network.statusCodeOrNull
import kotlin.coroutines.cancellation.CancellationException
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.PictureVerdicts
import com.valoser.futacha.shared.classic.appliesToThreadImage
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.toCompatPlainTextCached
import com.valoser.futacha.shared.classic.classicInlineLinksCached
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.media.FutabaMediaKind
import com.valoser.futacha.shared.media.classifyFutabaMedia
import com.valoser.futacha.shared.media.mediaFileExtension
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.readBoundedHttpResponseBytes
import com.valoser.futacha.shared.network.readHttpResponsePrefixBytes
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpHeaders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import coil3.request.ImageRequest
import com.valoser.futacha.shared.ui.image.FutabaExtensionFallbackPolicy
import com.valoser.futacha.shared.ui.image.futabaExtensionFallbackPolicy
import kotlin.math.ceil
import com.valoser.futacha.shared.classic.normalizeCompatPostMedia
import com.valoser.futacha.shared.classic.classicApuSmallThumbnailUrl
import com.valoser.futacha.shared.classic.isCompatApuSmallMediaUrl
import com.valoser.futacha.shared.classic.normalizeCompatApuSmallMediaUrl
import com.valoser.futacha.shared.classic.classicApuSmallSourceUrlsFromMessage

internal const val TOSHIAKI_DEFAULT_APU_SMALL_THUMB_METHOD = "表示する"

/**
 * Converts the existing Compose display edge to a Coil decode bound.
 *
 * Rounding up avoids requesting an image even one physical pixel smaller than
 * the rendered thumbnail. This changes decode work only; layout and gestures
 * continue to use their existing dp bounds.
 */
internal fun toshiakiThumbnailRequestSizePx(
    displaySizeDp: Float,
    density: Float
): Int {
    if (!displaySizeDp.isFinite() || !density.isFinite()) return 1
    return ceil(displaySizeDp.coerceAtLeast(0f) * density.coerceAtLeast(0f))
        .toInt()
        .coerceAtLeast(1)
}

/** Match the legacy adapter's max-edge/aspect-ratio thumbnail sizing. */
internal fun toshiakiThreadThumbnailBounds(
    maxSize: Int,
    sourceWidth: Int?,
    sourceHeight: Int?
): Pair<Int, Int> {
    val edge = maxSize.coerceAtLeast(1)
    val width = sourceWidth?.takeIf { it > 0 } ?: return edge to edge
    val height = sourceHeight?.takeIf { it > 0 } ?: return edge to edge
    return if (width >= height) {
        edge to (edge.toLong() * height / width).toInt().coerceAtLeast(1)
    } else {
        (edge.toLong() * width / height).toInt().coerceAtLeast(1) to edge
    }
}

internal fun toshiakiMediaFileIdentity(url: String?): String? = url
    ?.substringBefore('?')
    ?.substringBefore('#')
    ?.substringAfterLast('/')
    ?.trim()
    ?.lowercase()
    ?.takeIf(String::isNotBlank)

/** Return all visible あぷ小 links, including bare `fu123.jpg` filenames. */
internal fun toshiakiInlineApuSmallMediaUrls(messageHtml: String): List<String> =
    buildList {
        val plainMessage = postBodyHtmlFor(messageHtml, PostTextUse.ON_SCREEN).toCompatPlainTextCached()
        classicInlineLinksCached(messageHtml)
            .asSequence()
            // A quoted `>fu123.jpg` is part of the referenced post, not an
            // attachment belonging to the current post.  classicInlineLinks
            // intentionally reports every tappable link, so apply the same
            // quote exclusion here before creating gallery media.
            .filter { link ->
                val lineStart = plainMessage.lastIndexOf('\n', (link.start - 1).coerceAtLeast(0)) + 1
                !plainMessage.substring(lineStart, link.start.coerceIn(lineStart, plainMessage.length))
                    .trimStart()
                    .startsWith(">")
            }
            .map { it.url }
            .filter(::isCompatApuSmallMediaUrl)
            .forEach(::add)
        // Keep a parser/cache fallback for HTML variants whose visible text
        // is empty after sanitisation but still contains a bare fu filename.
        classicApuSmallSourceUrlsFromMessage(messageHtml).forEach(::add)
    }.distinct()

/**
 * Return only the inline uploader previews that the current compatibility
 * preference allows to be fetched and displayed in a post row.
 *
 * The original upload remains a link/viewer target even when this returns an
 * empty list.  This distinction is important: 「表示しない」 disables the
 * generated thumbnail, not the user's ability to open the fu… media.
 */
internal fun toshiakiVisibleInlineApuSmallMediaUrls(
    messageHtml: String,
    upsThumbnailMethod: String?,
    wifiConnected: Boolean
): List<String> = if (toshiakiApuSmallThumbEnabled(upsThumbnailMethod, wifiConnected))
    toshiakiInlineApuSmallMediaUrls(messageHtml) else emptyList()

internal fun normalizeCompatThreadSnapshot(snapshot: ClassicThreadSnapshot): ClassicThreadSnapshot =
    snapshot.copy(posts = snapshot.posts.map(::normalizeCompatPostMedia))

internal fun toshiakiMediaIdentity(post: ClassicPostSnapshot): String =
    post.mediaKey ?: post.postNo

/** A picture of the viewer, named by its post and its address: neither alone tells it. */
internal data class ToshiakiPictureId(val identity: String, val url: String?)

internal fun ClassicPostSnapshot.toshiakiPictureId(): ToshiakiPictureId =
    ToshiakiPictureId(toshiakiMediaIdentity(this), resolveCompatViewerMediaUrl(this))

/**
 * Unique layout keys for a media list. [toshiakiMediaIdentity] can repeat when a
 * cache/archive merge carries duplicate or blank post numbers (#29), and a
 * repeated pager key is a fatal Compose exception. The first occurrence keeps
 * the plain identity so that page retention across list changes is unchanged;
 * only later repeats receive an occurrence suffix.
 */
internal fun toshiakiUniqueMediaKeys(posts: List<ClassicPostSnapshot>): List<String> =
    com.valoser.futacha.shared.util.uniqueLazyTextKeys(posts) { toshiakiMediaIdentity(it) }

internal enum class ToshiakiGalleryTapAction {
    OPEN_VIEWER,
    SELECT_MEDIA
}

/**
 * The reference app saves immediately while save mode is active. Toshiaki compatibility
 * mode deliberately extends that interaction to selection so images and videos can be
 * exported together as a ZIP or folder.
 */
internal fun toshiakiGalleryTapAction(saveMode: Boolean): ToshiakiGalleryTapAction =
    if (saveMode) ToshiakiGalleryTapAction.SELECT_MEDIA else ToshiakiGalleryTapAction.OPEN_VIEWER

internal enum class ToshiakiGalleryBatchSaveFormat {
    ZIP,
    FOLDER
}

internal fun buildCompatGalleryBatchSaveMessage(
    format: ToshiakiGalleryBatchSaveFormat,
    succeeded: Int,
    failed: Int
): String = buildString {
    append(
        when (format) {
            ToshiakiGalleryBatchSaveFormat.ZIP -> "ZIPに"
            ToshiakiGalleryBatchSaveFormat.FOLDER -> "フォルダに"
        }
    )
    append(succeeded)
    append("件を保存しました")
    if (failed > 0) {
        append("\n")
        append(failed)
        append("件失敗しました")
    }
}

internal fun toshiakiBatchMediaUrls(posts: List<ClassicPostSnapshot>, includeNewsImages: Boolean = false): List<String> =
    posts.flatMap { post ->
        val primary = (post.imageUrl ?: post.thumbnailUrl)?.takeIf {
            classifyFutabaMedia(it) != FutabaMediaKind.UNSUPPORTED ||
                (includeNewsImages && post.imageUrl == post.thumbnailUrl && it.startsWith("https://", true))
        }
        listOfNotNull(primary) + toshiakiExtraAttachments(post).map { it.url }
    }.filter({ com.valoser.futacha.shared.service.isSupportedMediaSaveSource(it) }).distinct()

internal fun toshiakiBatchOutputFileNames(urls: List<String>): Map<String, String> {
    val usedNames = mutableSetOf<String>()
    return urls.distinct().mapIndexed { index, url ->
        val name = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
            .ifBlank { "media_${index + 1}.bin" }
        url to uniqueCompatMediaOutputName(name, usedNames)
    }.toMap()
}

/**
 * The name without its extension for each of [urls], for files whose extension only the answer tells. Unique over the
 * whole page and the same for a retry of a few of them, so a retried file never lands on another one's name.
 */
internal fun toshiakiBatchOutputStems(urls: List<String>): Map<String, String> {
    val usedNames = mutableSetOf<String>()
    return urls.distinct().mapIndexed { index, url ->
        val item = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
        val stem = item.substringBeforeLast('.', item).ifBlank { "media_${index + 1}" }
        // The longest extension stands in while the name is cut, so the real one always fits.
        url to uniqueCompatMediaOutputName(stem + LONGEST_EXTENSION, usedNames).removeSuffix(LONGEST_EXTENSION)
    }.toMap()
}

private const val LONGEST_EXTENSION = ".extensio"

internal fun uniqueCompatMediaOutputName(rawName: String, usedNames: MutableSet<String>): String {
    val safeName = rawName.replace(Regex("""[^A-Za-z0-9._()\-]"""), "_").trim('_').ifBlank { "media" }
    val extension = safeName.substringAfterLast('.', "").takeIf { it.isNotBlank() && it.length <= 8 }
        ?.let { ".$it" }.orEmpty()
    val stem = safeName.removeSuffix(extension)
    var suffix = ""
    var count = 0
    while (true) {
        val candidate = (stem.cutText(96 - suffix.length - extension.length) + suffix + extension).trim('_')
            .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "media$suffix"
        if (usedNames.add(candidate.lowercase())) return candidate
        suffix = "(${++count})"
    }
}

internal fun toshiakiGalleryOverflowLabels(): List<String> =
    listOf("表示オプション", "設定", "ヘルプ")

internal fun toshiakiViewerTopOverflowLabels(): List<String> =
    listOf("表示オプション", "ツールバー編集", "設定", "ヘルプ")

/** Exact item arrays used by reference app's titleless context menus. */
internal fun toshiakiCatalogContextLabels(): List<String> = listOf(
    "NGスレッドに登録",
    "NGスレッドとNGワードに登録",
    "NG画像に登録",
    "delを送信する",
    "delとNGスレッドに登録",
    "delとNGスレッドとNGワードに登録",
    "タブに追加する"
)

internal fun toshiakiGalleryContextBaseLabels(): List<String> = listOf(
    "元レスに移動する",
    "画像を保存する",
    "サムネイルを再読み込みする",
    "NG画像に登録",
    "リンクURLをコピー",
    "ブラウザーで開く",
    "URLを共有",
    "画像を共有"
)

internal fun toshiakiThreadImageContextBaseLabels(): List<String> =
    toshiakiGalleryContextBaseLabels().drop(1)

internal fun toshiakiViewerQuickMenuLabels(): List<String> =
    listOf("保存", "共有", "検索")

/**
 * The drawer's menu of a tab. A choice that asks the sites about every tab, and so also closes threads not marked as
 * fallen, says so in its words: 「落ちたスレを削除する」 did it silently, and closed threads kept to read later.
 */
internal enum class ToshiakiDrawerTabChoice(val label: String, val close: ToshiakiDrawerTabCloseAction?, val asksTheSites: Boolean) {
    FAVORITE("お気に入り", null, false),
    SELECTED("削除する", ToshiakiDrawerTabCloseAction.SELECTED, false),
    BELOW("下のスレを全て削除する", ToshiakiDrawerTabCloseAction.BELOW, false),
    OTHERS("他のスレを全て削除する", ToshiakiDrawerTabCloseAction.OTHERS, false),
    DEAD("落ちたスレを削除する", ToshiakiDrawerTabCloseAction.DEAD, false),
    DEAD_ASKED("確認して落ちたスレを削除する", null, true),
    ALL("全て削除する", ToshiakiDrawerTabCloseAction.ALL, false)
}

internal fun toshiakiDrawerTabContextLabels(): List<String> = ToshiakiDrawerTabChoice.entries.map { it.label }

internal fun toshiakiCanonicalMediaUrl(value: String): String =
    value.substringBefore('#').substringBefore('?').trimEnd('/')

/** Pure matching rule shared by thread-link routing and viewer regression tests. */
internal fun toshiakiViewerPostMatchesMediaUrl(
    post: ClassicPostSnapshot,
    url: String
): Boolean {
    val requested = toshiakiCanonicalMediaUrl(url)
    return listOfNotNull(
        post.imageUrl,
        post.thumbnailUrl,
        resolveCompatViewerMediaUrl(post)
    ).any { candidate -> toshiakiCanonicalMediaUrl(candidate) == requested }
}

/**
 * Where the picture at [url] tapped in post [postNo] stands in the viewer's list: that post's own when it has it (the same
 * address may stand in several posts, and the first of them has other words and another place to go back to), else the
 * post it does belong to (a link to another post's picture). The very address is looked for in every post before one that
 * is alike without its query: two news pictures differ in the query alone.
 */
internal fun toshiakiViewerMediaIndex(posts: List<ClassicPostSnapshot>, url: String, postNo: String): Int {
    val requested = url.substringBefore('#')
    val exact = posts.indices.filter {
        requested == posts[it].imageUrl?.substringBefore('#') || requested == posts[it].thumbnailUrl?.substringBefore('#')
    }
    (exact.firstOrNull { posts[it].postNo == postNo } ?: exact.firstOrNull())?.let { return it }
    val alike = posts.indices.filter { toshiakiViewerPostMatchesMediaUrl(posts[it], url) }
    return alike.singleOrNull { posts[it].postNo == postNo } ?: alike.singleOrNull() ?: -1
}

/**
 * Expand a post's explicit inline あぷ小 references into viewer media items.
 * The normal post model intentionally has one primary attachment; these
 * synthetic items let the gallery and pager include a second `fu…` image
 * without changing the displayed reply identity.
 */
private fun expandCompatInlineApuMedia(post: ClassicPostSnapshot): List<ClassicPostSnapshot> {
    val normalized = normalizeCompatPostMedia(post)
    val primaryMediaIdentities = setOfNotNull(
        toshiakiMediaFileIdentity(normalized.imageUrl),
        toshiakiMediaFileIdentity(normalized.thumbnailUrl)
    )
    val inlineUrls = toshiakiInlineApuSmallMediaUrls(normalized.messageHtml)
        .filterNot { toshiakiMediaFileIdentity(it) in primaryMediaIdentities }
    val extraAttachments = toshiakiExtraAttachments(normalized)
    return buildList {
        add(normalized)
        extraAttachments.forEachIndexed { index, attachment ->
            add(
                normalized.copy(
                    imageUrl = attachment.url,
                    thumbnailUrl = attachment.thumbnailUrl,
                    thumbnailWidth = attachment.thumbnailWidth,
                    thumbnailHeight = attachment.thumbnailHeight,
                    imageFileSizeBytes = attachment.sizeBytes,
                    mediaKey = "${normalized.postNo}::att::${index + 1}"
                )
            )
        }
        inlineUrls.forEachIndexed { index, url ->
            add(
                normalized.copy(
                    imageUrl = url,
                    thumbnailUrl = classicApuSmallThumbnailUrl(url)
                        .takeIf { classifyFutabaMedia(url) == FutabaMediaKind.VIDEO },
                    thumbnailWidth = null,
                    thumbnailHeight = null,
                    mediaKey = "${normalized.postNo}::apu::$index"
                )
            )
        }
    }
}

/**
 * The 2nd and 3rd files of an あいもげ post (the first is the post's own [ClassicPostSnapshot.imageUrl]). Empty for a
 * Futaba post, which never carries [ClassicPostSnapshot.attachments].
 */
internal fun toshiakiExtraAttachments(post: ClassicPostSnapshot): List<com.valoser.futacha.shared.model.PostAttachment> {
    if (post.attachments.size < 2) return emptyList()
    val primary = setOfNotNull(post.imageUrl, post.thumbnailUrl).map(::toshiakiCanonicalMediaUrl).toSet()
    return post.attachments.drop(1).filter { it.url.isNotBlank() && toshiakiCanonicalMediaUrl(it.url) !in primary }
}

internal fun toshiakiMediaPostsWithInlineApu(posts: List<ClassicPostSnapshot>): List<ClassicPostSnapshot> =
    posts.flatMap(::expandCompatInlineApuMedia)

internal fun toshiakiApuSmallThumbEnabled(method: String?, wifiConnected: Boolean): Boolean {
    return when (method?.trim()?.lowercase()) {
        null, "" -> true
        "none", "利用しない", "表示しない" -> false
        "wifi", "wi-fi回線のみ", "wi-fi回線のみ先読み" -> wifiConnected
        else -> true // load / preload / 表示する / 表示する(先読み)
    }
}

/**
 * Whether uploader media belongs in the gallery/viewer sequence.
 *
 * The reference app treats Wi-Fi as a preload policy: the placeholder and
 * gallery entry still exist on a metered connection. Only an explicitly
 * disabled setting removes uploader media from the gallery entirely.
 */
internal fun toshiakiApuSmallGalleryEnabled(method: String?): Boolean =
    when (method?.trim()?.lowercase()) {
        "none", "利用しない", "表示しない" -> false
        else -> true
    }

internal fun toshiakiPostHasVisibleMedia(
    post: ClassicPostSnapshot,
    upsThumbnailMethod: String? = null,
    wifiConnected: Boolean = false
): Boolean {
    if (post.mediaKey != null) return true
    val original = post.imageUrl ?: post.thumbnailUrl ?: return false
    return !isCompatApuSmallMediaUrl(original) ||
        toshiakiApuSmallThumbEnabled(upsThumbnailMethod, wifiConnected)
}

internal fun toshiakiPostHasViewerMedia(post: ClassicPostSnapshot): Boolean =
    post.mediaKey != null || post.imageUrl != null || post.thumbnailUrl != null

/**
 * Return the exact media sequence used by the compatibility viewer.
 *
 * The thread rows and the viewer apply the あぷ小 and image-NG filters.  Keeping
 * that filtering in one pure function is important because the index passed to
 * the pager must refer to this sequence, not to the unfiltered thread posts.
 */
internal fun toshiakiViewerMediaPosts(
    posts: List<ClassicPostSnapshot>,
    hiddenImages: Set<String> = emptySet(),
    hiddenPostNos: Set<String> = emptySet(),
    upsThumbnailMethod: String? = null,
    @Suppress("UNUSED_PARAMETER") wifiConnected: Boolean = false
): List<ClassicPostSnapshot> = toshiakiMediaPostsWithInlineApu(posts).filter { post ->
    toshiakiPostHasViewerMedia(post) &&
        ((post.imageUrl ?: post.thumbnailUrl)?.let(::isCompatApuSmallMediaUrl) != true ||
            toshiakiApuSmallGalleryEnabled(upsThumbnailMethod)) &&
        post.postNo !in hiddenPostNos &&
        !toshiakiMediaUrlIsNg(post.imageUrl, hiddenImages) &&
        !toshiakiMediaUrlIsNg(post.thumbnailUrl, hiddenImages)
}

internal fun toshiakiMediaUrlIsNg(url: String?, hiddenImages: Set<String>): Boolean =
    hiddenImages.isNotEmpty() && url != null && normalizeCompatApuSmallMediaUrl(url) in hiddenImages

/** The settings and rules the としあき gallery and viewer choose their pictures by. */
internal class ToshiakiMediaRules(
    val tab: com.valoser.futacha.shared.classic.ClassicTab,
    /** The thread's NG rules; its picture rules hide the pictures they match, whatever the switches below say. */
    val ngRules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    /** The rules of the common NG that apply here; they hide posts only. */
    val commonNgRules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    val lookAlikeThreshold: Int,
    /** 「NGレスの画像を画像一覧・ビューアで隠す」 (off while NG itself is off). */
    val hideNgPosts: Boolean,
    /** 連鎖NG. */
    val chain: Boolean,
    val upsThumbnailMethod: String?,
) {
    /** The addresses the picture rules name. */
    val hiddenImages: Set<String> = ngRules.asSequence()
        .filter { it.kind == com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE && it.appliesToThreadImage(tab.boardKey, tab.key) }
        .mapTo(mutableSetOf()) { normalizeCompatApuSmallMediaUrl(it.normalizedValue) }
    val lookAlikeRules: List<com.valoser.futacha.shared.classic.ClassicNgRule> =
        ngRules.filter { it.kind == com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE_PHASH && it.appliesToThreadImage(tab.boardKey, tab.key) }
}

/**
 * The pictures of [posts] the gallery and the viewer show, or whether [direct] (one picture opened from a link) may be
 * shown: the one decision for all of them. Hidden are
 * - the pictures a picture rule names or that look like one it registered (a post's other pictures stay), and
 * - with 「NGレスの画像を隠す」, those of the posts the thread's NG hides and, with 連鎖NG, of the replies the thread
 *   hides with them. The chain starts from every hidden post, also from one hidden for its picture: the gallery left
 *   those out, and a reply gone from the thread still had its picture here.
 *
 * [onUpdate] first has the pictures left by what is already known, then smaller lists as hashes arrive.
 */
internal suspend fun collectToshiakiShownMedia(
    httpClient: FutachaHttp?,
    store: com.valoser.futacha.shared.classic.ClassicStore?,
    posts: List<ClassicPostSnapshot>,
    rules: ToshiakiMediaRules,
    direct: ClassicPostSnapshot? = null,
    onUpdate: suspend (List<ClassicPostSnapshot>) -> Unit
) {
    val left = filterCompatNgMediaPosts(posts, rules.hideNgPosts, rules.ngRules + rules.commonNgRules, rules.tab)
    val chains = rules.hideNgPosts && rules.chain
    fun address(media: ClassicPostSnapshot): String = normalizeCompatApuSmallMediaUrl((media.imageUrl ?: media.thumbnailUrl).orEmpty())
    fun hiddenPicture(media: ClassicPostSnapshot, lookAlikes: Set<String>): Boolean =
        toshiakiMediaUrlIsNg(media.imageUrl, rules.hiddenImages) || toshiakiMediaUrlIsNg(media.thumbnailUrl, rules.hiddenImages) ||
            address(media) in lookAlikes
    val hiddenPosts: Set<String>
    val media: List<ClassicPostSnapshot>
    // The pictures that hide their post in the thread, and so start a chain: its own files, not a link in its words.
    val starts: List<ClassicPostSnapshot>
    withContext(AppDispatchers.parsing) {
        val kept = left.mapTo(HashSet()) { it.postNo }
        hiddenPosts = posts.mapNotNullTo(HashSet()) { post -> post.postNo.takeIf { it !in kept } }
        media = if (direct != null) listOf(direct) else toshiakiViewerMediaPosts(left, upsThumbnailMethod = rules.upsThumbnailMethod)
        starts = if (!chains) emptyList() else posts.flatMap(::toshiakiPostPictures)
    }
    var chainedFrom: Set<String>? = null
    var chained: Set<String> = emptySet()
    judgeCompatPictures(httpClient, store, starts + media, rules.lookAlikeRules, rules.lookAlikeThreshold, keyByMediaUrl = true) { verdicts ->
        onUpdate(withContext(AppDispatchers.parsing) {
            if (chains) {
                val from = starts.filter { hiddenPicture(it, verdicts.hidden) }.mapTo(HashSet(hiddenPosts)) { it.postNo }
                if (from != chainedFrom) {
                    chained = com.valoser.futacha.shared.classic.classicNgChain(posts, from, andHiddenOnes = true)
                    chainedFrom = from
                }
            }
            media.filter { it.postNo !in hiddenPosts && it.postNo !in chained && !hiddenPicture(it, verdicts.hidden) }
        })
    }
}

/** A post's own pictures (its first file and the 2nd and 3rd ones), each as a media item; none for a post without one. */
internal fun toshiakiPostPictures(post: ClassicPostSnapshot): List<ClassicPostSnapshot> =
    expandCompatInlineApuMedia(post).filter { it.mediaKey?.startsWith("${it.postNo}::apu::") != true && toshiakiPostHasViewerMedia(it) }

/**
 * What picture NG says of [posts] (by post number or, by [keyByMediaUrl], of each media address) under the look-alike
 * [rules], for the thread rows, the viewer and the gallery, which must not keep a spinner up while the originals are
 * fetched one by one. Every picture of a post counts, not only its first: one that matches hides the post. [onUpdate]
 * first receives the answers known at once (the in-memory hash cache and the persisted image-hash cache shared with the
 * catalog), then more as the remaining hashes are fetched; what is not known yet is told apart
 * ([PictureVerdicts.undecided]). Newly computed hashes are persisted best-effort.
 *
 * [madeFrom] is the list the answers are for, when [posts] was made from another one (the screen's own posts).
 */
internal suspend fun judgeCompatPictures(
    httpClient: FutachaHttp?,
    store: com.valoser.futacha.shared.classic.ClassicStore?,
    posts: List<ClassicPostSnapshot>,
    rules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    threshold: Int,
    fetch: ImagePhashFetch = ImagePhashFetch(),
    keyByMediaUrl: Boolean = false,
    madeFrom: List<*> = posts,
    onUpdate: suspend (PictureVerdicts) -> Unit
) {
    val input = com.valoser.futacha.shared.classic.PictureNgInput(madeFrom, rules, threshold)
    if (rules.isEmpty()) {
        onUpdate(PictureVerdicts.allShown(input))
        return
    }
    val idsByUrl = toshiakiImagePhashIdsByUrl(posts, keyByMediaUrl)
    val inMemory = toshiakiPhashCacheMutex.withLock {
        idsByUrl.keys.mapNotNull { url -> toshiakiPhashCache[url]?.let { url to it } }.toMap()
    }
    val similar = com.valoser.futacha.shared.classic.SimilarPictures.ofRules(rules, threshold)
    // Asked by address: a post may have several pictures, and several posts the same one.
    val candidates = idsByUrl.keys.map { it to it }
    suspend fun answer(found: FoundImagePhashes) {
        val matching = similar.idsLike(found.hashes)
        onUpdate(withContext(AppDispatchers.parsing) {
            val hidden = matching.flatMapTo(HashSet()) { idsByUrl.getValue(it) }
            PictureVerdicts(input, hidden, found.undecided.flatMapTo(HashSet()) { idsByUrl.getValue(it) } - hidden, found.ended)
        })
    }
    if (httpClient == null) {
        // Nothing can be fetched: what is stored decides, the rest stays undecided.
        answer(lookUpImagePhashes(candidates, storedImagePhashReader(store, "CompatMedia"), inMemory::get).foundWith(emptyMap(), ended = true))
    } else findImagePhashes(httpClient, store, "CompatMedia", candidates, fetch, memory = inMemory::get) { answer(it) }
}

internal suspend fun toshiakiImagePhashIdsByUrl(
    posts: List<ClassicPostSnapshot>,
    keyByMediaUrl: Boolean
): Map<String, List<String>> = withContext(AppDispatchers.parsing) {
    posts.asSequence().map(::normalizeCompatPostMedia).flatMap { post ->
        // The key stays the media address; what is hashed is an image (a video's thumbnail, as the catalog does).
        val key = post.imageUrl ?: post.thumbnailUrl
        val first = toshiakiPhashImageUrl(post.imageUrl, post.thumbnailUrl)?.let { url -> url to if (keyByMediaUrl) key ?: url else post.postNo }
        // A media item stands for one picture; a post for all its files.
        val others = if (keyByMediaUrl || post.mediaKey != null) emptyList() else toshiakiExtraAttachments(post)
            .mapNotNull { file -> toshiakiPhashImageUrl(file.url, file.thumbnailUrl)?.let { it to post.postNo } }
        listOfNotNull(first) + others
    }.distinct().groupBy({ it.first }, { it.second })
}

/**
 * Fetches image hashes for (id, url) candidates in order, bounded per request
 * and for the whole batch. [onPartial] receives the hashes found so far every
 * [publishEvery] results and at the end, so callers can hide matches before the
 * batch finishes. Returns what was found before the batch budget ran out;
 * unchecked images stay visible, as before.
 */
@IgnorableReturnValue // callers may take the values through onComputed as they are made (kept by a cut-short run too)
internal suspend fun collectCompatImagePhashes(
    httpClient: FutachaHttp,
    candidates: List<Pair<String, String>>,
    batchTimeoutMillis: Long = TOSHIAKI_PHASH_BATCH_TIMEOUT_MILLIS,
    requestTimeoutMillis: Long = TOSHIAKI_PHASH_REQUEST_TIMEOUT_MILLIS,
    publishEvery: Int = 16,
    onComputed: (String, String) -> Unit = { _, _ -> },
    onPartial: (Map<String, String>) -> Unit = {},
    concurrency: Int = TOSHIAKI_PHASH_FETCH_CONCURRENCY,
    resolveMissingUrl: (suspend (String) -> String?)? = null,
    fallbackImageUrl: ((String) -> String?)? = null,
    cachedImageLoader: coil3.ImageLoader? = null,
    continueAfterBudget: Boolean = false
): Map<String, String> {
    val found = linkedMapOf<String, String>()
    collectCompatImagePhashesConcurrently(
        httpClient = httpClient,
        candidates = candidates,
        batchTimeoutMillis = batchTimeoutMillis,
        continueAfterBudget = continueAfterBudget,
        requestTimeoutMillis = requestTimeoutMillis,
        publishEvery = publishEvery,
        concurrency = concurrency,
        resolveMissingUrl = resolveMissingUrl,
        fallbackImageUrl = fallbackImageUrl,
        cachedImageLoader = cachedImageLoader,
        onComputed = { id, phash ->
            found[id] = phash
            onComputed(id, phash)
        },
        onPublish = { onPartial(found.toMap()) }
    )
    return found
}

/**
 * Worker-slot version of the batch fetch behind [collectCompatImagePhashes]: up to
 * [concurrency] images are fetched at the same time (the per-URL locks and the
 * process-wide hash cache still apply), while every result is handed to [onComputed]
 * one at a time from the calling coroutine, so callers need no locking. [onPublish]
 * runs after every [publishEvery] results and once more at the end (also when the
 * batch budget ran out). If the caller is cancelled, results that already arrived are
 * still handed to [onComputed] (so callers can persist them), but nothing is published.
 */
internal suspend fun collectCompatImagePhashesConcurrently(
    httpClient: FutachaHttp,
    candidates: List<Pair<String, String>>,
    batchTimeoutMillis: Long = TOSHIAKI_PHASH_BATCH_TIMEOUT_MILLIS,
    requestTimeoutMillis: Long = TOSHIAKI_PHASH_REQUEST_TIMEOUT_MILLIS,
    publishEvery: Int = 16,
    concurrency: Int = TOSHIAKI_PHASH_FETCH_CONCURRENCY,
    resolveMissingUrl: (suspend (String) -> String?)? = null,
    fallbackImageUrl: ((String) -> String?)? = null,
    cachedImageLoader: coil3.ImageLoader? = null,
    onComputed: suspend (String, String) -> Unit,
    onPublish: suspend () -> Unit,
    continueAfterBudget: Boolean = false
) {
    if (candidates.isEmpty()) return
    var sincePublish = 0
    val results = Channel<Pair<String, String>>(Channel.UNLIMITED)
    try {
        // With [continueAfterBudget] (the catalogs' image NG) the budget only publishes what arrived so far; the rest
        // keeps loading until done or until the caller is cancelled, so no cell is left unjudged.
        withTimeoutOrNull(if (continueAfterBudget) Long.MAX_VALUE else batchTimeoutMillis) {
            coroutineScope {
                val queue = Channel<Pair<String, String>>(Channel.UNLIMITED)
                candidates.forEach { queue.trySend(it) }
                queue.close()
                val workers = List(concurrency.coerceIn(1, candidates.size)) {
                    launch {
                        for ((id, url) in queue) {
                            val phash = withTimeoutOrNull(requestTimeoutMillis) {
                                fetchCompatImagePhash(httpClient, url,
                                    fallbackImageUrl = fallbackImageUrl?.invoke(id),
                                    cachedImageLoader = cachedImageLoader,
                                    resolveMissingUrl = resolveMissingUrl?.let { resolve -> { resolve(id) } }).getOrNull()
                            }
                            if (phash == null) { imagePhashFailures.failed(url); continue }
                            imagePhashFailures.fetched(url)
                            results.trySend(id to phash)
                        }
                    }
                }
                launch {
                    workers.joinAll()
                    results.close()
                }
                val budgetTimer = if (continueAfterBudget) launch {
                    kotlinx.coroutines.delay(batchTimeoutMillis)
                    results.trySend(TOSHIAKI_PHASH_BUDGET_MARK to "")
                } else null
                for ((id, phash) in results) {
                    if (id === TOSHIAKI_PHASH_BUDGET_MARK) {
                        if (sincePublish > 0) { sincePublish = 0; onPublish() }
                        continue
                    }
                    onComputed(id, phash)
                    if (++sincePublish >= publishEvery) {
                        sincePublish = 0
                        onPublish()
                    }
                }
                budgetTimer?.cancel()
            }
        }
    } finally {
        // A result that arrived while the budget ran out or the caller was cancelled
        // is still a valid hash; do not drop it.
        withContext(NonCancellable) {
            while (true) {
                val (id, phash) = results.tryReceive().getOrNull() ?: break
                if (id === TOSHIAKI_PHASH_BUDGET_MARK) continue
                onComputed(id, phash)
                sincePublish++
            }
        }
    }
    if (sincePublish > 0) onPublish()
}

/** Resolve a viewer launch by post identity before falling back to its old index. */
internal fun toshiakiViewerInitialPage(
    posts: List<ClassicPostSnapshot>,
    requestedPostNo: String?,
    fallbackIndex: Int
): Int {
    if (posts.isEmpty()) return 0
    val identityIndex = requestedPostNo
        ?.let { identity -> posts.indexOfFirst { toshiakiMediaIdentity(it) == identity } }
        ?.takeIf { it >= 0 }
    return (identityIndex ?: fallbackIndex).coerceIn(0, posts.lastIndex)
}

/**
 * reference app 18-20 opens the gallery from the thread toolbar at the first
 * media of the post being read, or of a later post; past the last one it
 * opens at the last media. Post numbers grow along a thread.
 */
internal fun toshiakiGalleryIndexAtOrAfterPost(
    posts: List<ClassicPostSnapshot>,
    readingPostNo: String?
): Int? {
    if (posts.isEmpty()) return null
    val reading = readingPostNo?.toLongOrNull() ?: return null
    val index = posts.indexOfFirst { (it.postNo.toLongOrNull() ?: Long.MIN_VALUE) >= reading }
    return if (index >= 0) index else posts.lastIndex
}

/**
 * A viewer toolbar command has an absolute destination in both reference app.
 * It must not be resolved through the caller-sensitive system Back behavior.
 */
internal sealed interface ToshiakiViewerNavigationTarget {
    data class SourcePost(val anchor: ScrollAnchor) : ToshiakiViewerNavigationTarget
    data class Gallery(val index: Int, val mediaIdentity: String?) : ToshiakiViewerNavigationTarget
}

internal fun toshiakiViewerNavigationTarget(
    actionKey: String,
    posts: List<ClassicPostSnapshot>,
    currentPage: Int,
    snapshotRevision: Long
): ToshiakiViewerNavigationTarget? {
    val page = currentPage.coerceIn(0, posts.lastIndex.coerceAtLeast(0))
    val post = posts.getOrNull(page)
    return when (actionKey) {
        "back" -> post?.let {
            ToshiakiViewerNavigationTarget.SourcePost(
                ScrollAnchor(
                    postNo = it.postNo,
                    fallbackIndex = it.position.coerceAtLeast(0),
                    snapshotRevision = snapshotRevision
                )
            )
        }
        "gallery" -> ToshiakiViewerNavigationTarget.Gallery(
            index = page,
            mediaIdentity = post?.let(::toshiakiMediaIdentity)
        )
        else -> null
    }
}

/**
 * Compatibility chrome prefers the small thumbnail, but current Futaba content can expose
 * only a source URL (notably bare fu/f uploader names resolved by the thread parser).
 */
internal fun resolveCompatPostPreviewUrl(
    post: ClassicPostSnapshot,
    upsThumbnailMethod: String? = null,
    wifiConnected: Boolean = false
): String? {
    val original = post.imageUrl ?: post.thumbnailUrl ?: return null
    if (isCompatApuSmallMediaUrl(original)) {
        // Callers outside a thread screen (legacy save/share previews and
        // compatibility tests) have no per-thread setting; preserve their
        // historical source-image fallback.
        if (upsThumbnailMethod == null && classifyFutabaMedia(original) == FutabaMediaKind.VIDEO) {
            return post.thumbnailUrl ?: classicApuSmallThumbnailUrl(original) ?: original
        }
        if (!toshiakiApuSmallThumbEnabled(upsThumbnailMethod, wifiConnected)) return null
        return if (classifyFutabaMedia(original) == FutabaMediaKind.VIDEO) {
            post.thumbnailUrl ?: classicApuSmallThumbnailUrl(original) ?: original
        } else {
            // Use one stable source request.  Successful memory/disk entries
            // are reused immediately when a tab or gallery is reopened.
            post.imageUrl ?: original
        }
    }
    return post.thumbnailUrl ?: post.imageUrl
}

internal fun resolveCompatCatalogPreviewUrl(
    item: CatalogItem,
    lowQuality: Boolean = false
): String? = if (lowQuality && !isAimogeNewsBoard(item.threadUrl)) {
    item.thumbnailUrl
        ?.let(::smallThumbnailUrl)
        ?: item.fullImageUrl
} else {
    item.thumbnailUrl ?: item.fullImageUrl
}

/**
 * Applies the final reference app catalog quality policy.
 *
 * reference app only recognized a network whose legacy type name was `MOBILE`.
 * reference app deliberately changed this to Android's metered/unmetered decision, so
 * Ethernet and a user-marked unmetered connection retain normal thumbnails.
 */
internal fun shouldUseCompatCatalogLowQuality(
    alwaysLowQuality: Boolean,
    meteredOnlyLowQuality: Boolean,
    isUnmeteredConnection: Boolean
): Boolean = alwaysLowQuality || (meteredOnlyLowQuality && !isUnmeteredConnection)

/**
 * Applies reference app's Viewer preload values (`usually`, `wifi`, `none`).
 *
 * Early compatibility builds persisted the visible Japanese labels instead,
 * so keep accepting those labels while every new write uses the reference app raw value.
 * Unknown or missing values retain the reference default (`usually`).
 */
internal fun shouldPreloadCompatViewer(
    storedMode: String?,
    isUnmeteredConnection: Boolean
): Boolean = when (storedMode?.trim()?.lowercase()) {
    "none", "off", "利用しない" -> false
    "wifi", "wi-fi回線のみ" -> isUnmeteredConnection
    else -> true
}

/**
 * Candidate order used by the legacy catalog card.
 *
 * reference app passes the catalog's thumbnail (`strSrc`) to the image loader
 * even when the catalog parser also knows a source-image URL.  Loading the
 * source image first is both slower and can fail for media whose extension is
 * only valid on the source endpoint.  Keep the thumbnail first and retry the
 * source only when the thumbnail cannot be decoded.
 */
internal fun toshiakiCatalogPreviewCandidates(
    item: CatalogItem,
    lowQuality: Boolean = false
): List<String> = buildList {
    if (lowQuality) {
        resolveCompatCatalogPreviewUrl(item, lowQuality = true)
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
    }
    item.thumbnailUrl?.takeIf { it.isNotBlank() }?.let(::add)
    item.fullImageUrl
        ?.takeIf { it.isNotBlank() && it != item.thumbnailUrl }
        ?.let(::add)

    // The tutorial board is intentionally backed by the checked-in HTML
    // fixture. Its URLs use an example.com host, so a network image loader
    // can never resolve them. The Android host supplies a matching packaged
    // drawable as the last candidate so real boards still use their
    // server-provided thumbnail first.
    if (item.thumbnailUrl.orEmpty().contains("example.com", ignoreCase = true) ||
        item.fullImageUrl.orEmpty().contains("example.com", ignoreCase = true)
    ) {
        add("android.resource://com.valoser.futacha/drawable/compat_fixture_catalog_thumb")
    }
}.distinct()

/** Viewer/save/share actions must use the original media whenever one exists. */
internal fun resolveCompatViewerMediaUrl(post: ClassicPostSnapshot): String? =
    post.imageUrl ?: post.thumbnailUrl

internal fun isCompatVideoMediaUrl(url: String): Boolean =
    classifyFutabaMedia(url) == FutabaMediaKind.VIDEO

internal fun isCompatImageMediaUrl(url: String): Boolean =
    classifyFutabaMedia(url) == FutabaMediaKind.IMAGE

internal fun toshiakiMediaExtension(url: String): String = mediaFileExtension(url)

/**
 * Image requests in compatibility mode must be tolerant of old Futaba
 * mirrors that publish a valid image under a stale extension.  Do not include
 * video fallbacks here: a broken image thumbnail must never turn into an
 * automatically loaded video.
 */
internal fun ImageRequest.Builder.toshiakiImageFallbackPolicy(): ImageRequest.Builder =
    futabaExtensionFallbackPolicy(
        FutabaExtensionFallbackPolicy(
            maxAttempts = 5,
            allowVideoFallback = false,
            preferStaticCandidates = true,
            maxVideoAttempts = 0
        )
    )

/**
 * reference app removed the legacy WebM→same-stem-MP4 switch because the guessed MP4
 * normally does not exist and can prevent an otherwise valid WebM from playing.
 * Keep the old argument for backup/source compatibility, but deliberately make
 * it inert and always play the URL that the post actually supplied.
 */
internal fun toshiakiVideoPlaybackCandidates(
    url: String,
    @Suppress("UNUSED_PARAMETER")
    switchWebmToMp4: Boolean
): List<String> = listOf(url)

internal data class ToshiakiRemoteMediaInfo(
    val contentType: String?,
    val contentLengthBytes: Long?
)

private const val TOSHIAKI_EXIF_HEADER_LIMIT_BYTES = 1_048_576

private const val TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS = 8_000L
/** A media read not done within [TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS]: a failure of its own, never a cancel of the caller. */
private const val TOSHIAKI_MEDIA_INFO_TIMED_OUT = "画像の情報を時間内に読めませんでした"

private const val TOSHIAKI_APNG_SCAN_LIMIT_BYTES = 1_048_576

private val toshiakiApngScanSemaphore = Semaphore(2)

/**
 * App-scope cache for the APNG badge lookup performed by the compatibility
 * gallery. Both positive and negative results are retained: a static PNG must
 * not trigger another Range request every time the gallery is reopened (#73).
 *
 * A load runs on the mode's scope, shared by every caller that asks while it runs, and is stopped once the last caller
 * waiting for it leaves (each counted in and out once): before, a cell scrolled away (or a gallery closed) stopped only
 * its own wait, and the loads went on queuing for the two permits for minutes after nobody wanted them.
 */
internal class ToshiakiApngMarkerCache(
    private val scope: CoroutineScope,
    private val maxEntries: Int = 1_024
) {
    private val mutex = Mutex()
    private val values = LinkedHashMap<String, Boolean>()
    private class Flight {
        lateinit var answer: Deferred<Result<Boolean>>
        var waiters = 0
    }
    private val inFlight = mutableMapOf<String, Flight>()

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    suspend fun get(url: String): Boolean? = mutex.withLock {
        takeCached(normalizeKey(url))
    }

    suspend fun getOrLoad(
        url: String,
        loader: suspend () -> Result<Boolean>
    ): Result<Boolean> {
        val key = normalizeKey(url)
        var created = false
        val flight = mutex.withLock {
            takeCached(key)?.let { return Result.success(it) }
            (inFlight[key] ?: Flight().also { made ->
                made.answer = scope.async(start = CoroutineStart.LAZY) {
                    try {
                        loader().also { result ->
                            mutex.withLock {
                                if (result.isSuccess) putCached(key, result.getOrThrow())
                            }
                        }
                    } finally {
                        // Cancellation must not leave a completed/cancelled request in
                        // the de-duplication map and permanently poison this URL.
                        withContext(NonCancellable) {
                            mutex.withLock { if (inFlight[key] === made) inFlight.remove(key) }
                        }
                    }
                }
                inFlight[key] = made
                created = true
            }).also { it.waiters++ }
        }
        if (created) {
            val _ = flight.answer.start() // true: made lazy just above
        }
        try {
            return flight.answer.await()
        } finally {
            // The last caller out takes the load off the map (a new caller starts a fresh one) and stops it.
            val nobodyWaits = withContext(NonCancellable) {
                mutex.withLock {
                    (--flight.waiters == 0).also { last -> if (last && inFlight[key] === flight) inFlight.remove(key) }
                }
            }
            if (nobodyWaits && !flight.answer.isCompleted) flight.answer.cancel()
        }
    }

    suspend fun invalidate(url: String) {
        mutex.withLock { values.remove(normalizeKey(url)) }
    }

    internal suspend fun cachedEntryCount(): Int = mutex.withLock { values.size }

    private fun takeCached(key: String): Boolean? {
        val value = values.remove(key) ?: return null
        values[key] = value
        return value
    }

    private fun putCached(key: String, value: Boolean) {
        values.remove(key)
        values[key] = value
        while (values.size > maxEntries) {
            values.remove(values.keys.first())
        }
    }

    private fun normalizeKey(url: String): String =
        normalizeCompatApuSmallMediaUrl(url.trim()).substringBefore('#')
}

/**
 * Detect the APNG animation-control chunk without decoding the image. The scan stops at
 * the first image-data/end chunk and never examines more than the bounded prefix fetched
 * by [fetchCompatApngMarker], matching reference app's one-megabyte safety boundary.
 */
internal fun isCompatApngHeader(bytes: ByteArray): Boolean {
    if (imageSignatureOf(bytes) != ImageSignature.PNG) return false
    var offset = 8
    while (offset + 8 <= bytes.size && offset < TOSHIAKI_APNG_SCAN_LIMIT_BYTES) {
        val length = ((bytes[offset].toLong() and 0xffL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xffL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xffL) shl 8) or
            (bytes[offset + 3].toLong() and 0xffL)
        if (length > Int.MAX_VALUE) return false
        val type = bytes.copyOfRange(offset + 4, offset + 8).decodeToString()
        if (type == "acTL") return true
        if (type == "IDAT" || type == "IEND") return false
        val next = offset.toLong() + 12L + length
        if (next > bytes.size || next > TOSHIAKI_APNG_SCAN_LIMIT_BYTES) return false
        offset = next.toInt()
    }
    return false
}

internal suspend fun fetchCompatApngMarker(
    httpClient: FutachaHttp,
    url: String
): Result<Boolean> = runSuspendCatchingPreservingCancellation {
    toshiakiApngScanSemaphore.withPermit {
        val bytes = withinTimeFromTheCall(AppDispatchers.io, TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS) {
            // Streamed: a server that ignores Range gives the same start, and the rest is not received.
            httpClient.get(url, listOf(HttpHeaders.Range to "bytes=0-${TOSHIAKI_APNG_SCAN_LIMIT_BYTES - 1}")) { response ->
                check(response.isSuccess) { "HTTP ${response.status}" }
                readHttpResponsePrefixBytes(
                    response = response, statuses = BodyStatuses.SuccessOnly,
                    maxBytes = TOSHIAKI_APNG_SCAN_LIMIT_BYTES,
                    totalTimeoutMillis = TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS
                )
            }
        } ?: error(TOSHIAKI_MEDIA_INFO_TIMED_OUT)
        withContext(AppDispatchers.parsing) { isCompatApngHeader(bytes) }
    }
}

/**
 * Read the small JPEG header needed by the viewer's information dialog: the first megabyte, whether the server sends
 * only that (206) or ignores the Range and sends the whole image (200). The rest is not received. Before, a 200 whose
 * length passed the megabyte was refused, so a large image of such a server never showed its Exif.
 */
internal suspend fun fetchCompatExifSummary(
    httpClient: FutachaHttp,
    url: String
): Result<String> = runSuspendCatchingPreservingCancellation {
    val responseBytes = withinTimeFromTheCall(AppDispatchers.io, TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS) {
        httpClient.get(url, listOf(HttpHeaders.Range to "bytes=0-${TOSHIAKI_EXIF_HEADER_LIMIT_BYTES - 1}")) { response ->
            check(response.isSuccess) { "HTTP ${response.status}" }
            readHttpResponsePrefixBytes(
                response = response, statuses = BodyStatuses.SuccessOnly,
                maxBytes = TOSHIAKI_EXIF_HEADER_LIMIT_BYTES,
                totalTimeoutMillis = TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS
            )
        }
    } ?: error(TOSHIAKI_MEDIA_INFO_TIMED_OUT)
    withContext(AppDispatchers.parsing) { parseCompatExifSummary(responseBytes) }
}

internal fun parseCompatExifSummary(bytes: ByteArray): String {
    if (bytes.size < 4 || (bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) {
        return "なし"
    }
    var offset = 2
    while (offset + 4 <= bytes.size) {
        if ((bytes[offset].toInt() and 0xFF) != 0xFF) {
            offset++
            continue
        }
        while (offset < bytes.size && (bytes[offset].toInt() and 0xFF) == 0xFF) offset++
        if (offset >= bytes.size) break
        val marker = bytes[offset].toInt() and 0xFF
        offset++
        if (marker == 0xD9 || marker == 0xDA) break
        if (marker in 0xD0..0xD7) continue
        if (offset + 2 > bytes.size) break
        val segmentLength = unsignedShort(bytes, offset)
        if (segmentLength < 2 || offset + segmentLength > bytes.size) break
        if (marker == 0xE1 && segmentLength >= 8 &&
            bytes.copyOfRange(offset + 2, offset + 8).contentEquals(byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0))
        ) {
            return parseCompatExifTiff(bytes, offset + 8, offset + segmentLength)
        }
        offset += segmentLength
    }
    return "なし"
}

private fun parseCompatExifTiff(bytes: ByteArray, start: Int, end: Int): String {
    if (start + 8 > end) return "なし"
    val littleEndian = when {
        bytes[start].toInt() == 'I'.code && bytes[start + 1].toInt() == 'I'.code -> true
        bytes[start].toInt() == 'M'.code && bytes[start + 1].toInt() == 'M'.code -> false
        else -> return "なし"
    }
    if (readShort(bytes, start + 2, littleEndian) != 42) return "なし"
    val firstIfd = readInt(bytes, start + 4, littleEndian).toLong()
    if (firstIfd !in 8L until (end - start).toLong()) return "なし"
    val values = linkedMapOf<Int, ExifValue>()
    val visitedIfds = mutableSetOf<Int>()
    parseCompatExifIfd(
        bytes = bytes,
        start = start,
        end = end,
        relativeOffset = firstIfd.toInt(),
        littleEndian = littleEndian,
        values = values,
        visitedIfds = visitedIfds
    )
    // Camera fields such as FNumber and ExposureTime normally live in the
    // Exif sub-IFD, referenced by tag 0x8769 from the primary IFD.
    (values[0x8769] as? ExifValue.Whole)?.value?.takeIf { it <= Int.MAX_VALUE }?.toInt()?.let { exifIfdOffset ->
        parseCompatExifIfd(
            bytes = bytes,
            start = start,
            end = end,
            relativeOffset = exifIfdOffset,
            littleEndian = littleEndian,
            values = values,
            visitedIfds = visitedIfds
        )
    }
    val labels = listOf(
        0x0132 to "撮影日時",
        0x9003 to "撮影日時",
        0x829D to "絞り値",
        0x829A to "露出時間",
        0x8827 to "ISO 感度",
        0x920A to "焦点距離",
        0x010F to "メーカー",
        0x0110 to "モデル",
        0x0112 to "向き"
    )
    return labels.asSequence()
        .mapNotNull { (tag, label) ->
            values[tag]?.let { value ->
                when (tag) {
                    0x829D -> "絞り値: f/${value.decimalText(EXIF_DECIMAL_PLACES)}"
                    0x829A -> "露出時間: ${formatCompatExifExposure(value)} 秒"
                    0x920A -> "焦点距離: ${value.decimalText(EXIF_DECIMAL_PLACES)} mm"
                    else -> "$label: ${value.decimalText(EXIF_DECIMAL_PLACES)}"
                }
            }
        }
        .distinct()
        .take(8)
        .joinToString("\n")
        .ifBlank { "なし" }
}

private fun parseCompatExifIfd(
    bytes: ByteArray,
    start: Int,
    end: Int,
    relativeOffset: Int,
    littleEndian: Boolean,
    values: MutableMap<Int, ExifValue>,
    visitedIfds: MutableSet<Int>
) {
    if (relativeOffset < 0 || relativeOffset >= end - start || !visitedIfds.add(relativeOffset)) return
    val entryCountOffset = start + relativeOffset
    if (entryCountOffset + 2 > end) return
    val entryCount = readShort(bytes, entryCountOffset, littleEndian)
    repeat(entryCount) { index ->
        val entry = entryCountOffset + 2 + index * 12
        if (entry + 12 > end) return@repeat
        val tag = readShort(bytes, entry, littleEndian)
        // Only what is shown is taken out: thousands of tags may each name the same long text, and a copy of each used up
        // the memory.
        if (tag !in COMPAT_EXIF_READ_TAGS) return@repeat
        val type = readShort(bytes, entry + 2, littleEndian)
        val count = readInt(bytes, entry + 4, littleEndian).toLong()
        val byteCount = exifTypeSize(type)?.let { it * count } ?: return@repeat
        if (count <= 0 || byteCount > Int.MAX_VALUE) return@repeat
        val valueOffset = if (byteCount <= 4L) entry + 8 else {
            val relative = readInt(bytes, entry + 8, littleEndian).toLong()
            if (relative < 0 || relative >= (end - start).toLong()) return@repeat
            start + relative.toInt()
        }
        if (
            valueOffset < start || valueOffset > end ||
            byteCount > (end - valueOffset).toLong()
        ) return@repeat
        val valueEnd = valueOffset + byteCount.toInt()
        // Each type by its own sign (TIFF 6.0): SHORT, LONG and RATIONAL are unsigned, SLONG and SRATIONAL signed.
        // A rational is kept as its two numbers; a zero denominator is no value.
        val value: ExifValue? = when (type) {
            2 -> bytes.copyOfRange(valueOffset, minOf(valueEnd, valueOffset + COMPAT_EXIF_TEXT_MAX_BYTES))
                .decodeToString()
                .trimEnd('\u0000', ' ', '\n', '\r')
                .takeIf(String::isNotBlank)
                ?.let(ExifValue::Text)
            3 -> ExifValue.Whole(readShort(bytes, valueOffset, littleEndian).toLong())
            4 -> ExifValue.Whole(readInt(bytes, valueOffset, littleEndian).toLong() and UNSIGNED_INT_MASK)
            9 -> ExifValue.Whole(readInt(bytes, valueOffset, littleEndian).toLong())
            5 -> ExifValue.ratioOrNull(
                readInt(bytes, valueOffset, littleEndian).toLong() and UNSIGNED_INT_MASK,
                readInt(bytes, valueOffset + 4, littleEndian).toLong() and UNSIGNED_INT_MASK
            )
            10 -> ExifValue.ratioOrNull(
                readInt(bytes, valueOffset, littleEndian).toLong(),
                readInt(bytes, valueOffset + 4, littleEndian).toLong()
            )
            else -> null
        }
        if (value != null) values[tag] = value
    }
}

private const val UNSIGNED_INT_MASK = 0xFFFF_FFFFL
private const val EXIF_DECIMAL_PLACES = 2

/** The tags the summary shows, and the one that leads to the camera's own list. */
private val COMPAT_EXIF_READ_TAGS = setOf(0x0132, 0x9003, 0x829D, 0x829A, 0x8827, 0x920A, 0x010F, 0x0110, 0x0112, 0x8769)
private const val COMPAT_EXIF_TEXT_MAX_BYTES = 1024
private const val EXIF_SHORT_EXPOSURE_DECIMAL_PLACES = 6

/**
 * An Exif value as it was written: text, a whole number, or a rational kept as its two numbers (never a double, which
 * cut 1.5 s to 1 s and 4.3 mm to 4 mm when it was made an integer). Shown with [decimalText].
 */
internal sealed interface ExifValue {
    fun decimalText(places: Int): String

    data class Text(val text: String) : ExifValue {
        override fun decimalText(places: Int) = text
    }

    data class Whole(val value: Long) : ExifValue {
        override fun decimalText(places: Int) = value.toString()
    }

    /** [numerator] / [denominator], reduced, the denominator positive. */
    data class Ratio(val numerator: Long, val denominator: Long) : ExifValue {
        override fun decimalText(places: Int): String =
            java.math.BigDecimal.valueOf(numerator)
                .divide(java.math.BigDecimal.valueOf(denominator), places, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString()
    }

    companion object {
        fun ratioOrNull(numerator: Long, denominator: Long): ExifValue? {
            if (denominator == 0L) return null
            val sign = if (denominator < 0) -1 else 1
            val divisor = gcd(kotlin.math.abs(numerator), kotlin.math.abs(denominator)).coerceAtLeast(1)
            return Ratio(sign * numerator / divisor, sign * denominator / divisor)
        }

        private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
    }
}

/**
 * An exposure time: a unit fraction (1/125) only when the value is exactly one, otherwise a decimal (0.8, 1.5). Before,
 * 1.5 s was 1 s and 0.8 s was 1/1 s.
 */
internal fun formatCompatExifExposure(value: ExifValue): String = when (value) {
    is ExifValue.Ratio -> when {
        value.numerator == 1L && value.denominator > 1L -> "1/${value.denominator}"
        value.numerator in 1 until value.denominator -> value.decimalText(EXIF_SHORT_EXPOSURE_DECIMAL_PLACES)
        else -> value.decimalText(EXIF_DECIMAL_PLACES)
    }
    else -> value.decimalText(EXIF_DECIMAL_PLACES)
}

private fun exifTypeSize(type: Int): Long? = when (type) {
    1, 2, 7 -> 1L
    3 -> 2L
    4, 9 -> 4L
    5, 10 -> 8L
    else -> null
}

private fun unsignedShort(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

private fun readShort(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
    val first = bytes[offset].toInt() and 0xFF
    val second = bytes[offset + 1].toInt() and 0xFF
    return if (littleEndian) first or (second shl 8) else (first shl 8) or second
}

private fun readInt(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
    val b0 = bytes[offset].toInt() and 0xFF
    val b1 = bytes[offset + 1].toInt() and 0xFF
    val b2 = bytes[offset + 2].toInt() and 0xFF
    val b3 = bytes[offset + 3].toInt() and 0xFF
    return if (littleEndian) {
        b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    } else {
        (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }
}

internal suspend fun fetchCompatRemoteMediaInfo(
    httpClient: FutachaHttp,
    url: String
): Result<ToshiakiRemoteMediaInfo> = runSuspendCatchingPreservingCancellation {
    httpClient.execute(HttpRequestSpec(HttpMethodName.HEAD, url)) { response ->
        check(response.isSuccess) { "HTTP ${response.status}" }
        ToshiakiRemoteMediaInfo(
            contentType = response.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim(),
            contentLengthBytes = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.takeIf { it >= 0L }
        )
    }
}

private const val TOSHIAKI_PHASH_MAX_IMAGE_BYTES = 16L * 1024L * 1024L

private const val TOSHIAKI_PHASH_CACHE_MAX_ENTRIES = 512

internal const val TOSHIAKI_PHASH_REQUEST_TIMEOUT_MILLIS = 3_000L

// Mobile links finished only 5-10 images per 15 s batch when fetched one by one.
internal const val TOSHIAKI_PHASH_FETCH_CONCURRENCY = 3

private val TOSHIAKI_PHASH_BUDGET_MARK = charArrayOf('\u0000').concatToString()

internal const val TOSHIAKI_PHASH_BATCH_TIMEOUT_MILLIS = 15_000L

private val toshiakiPhashCacheMutex = Mutex()

private val toshiakiPhashCache = LinkedHashMap<String, String>()

/** A fetch running now and the callers waiting for it (counted under [toshiakiPhashFlights]' monitor). */
private class ToshiakiPhashFlight(val answer: kotlinx.coroutines.Deferred<Result<String>>, var waiters: Int = 0)

/** The fetches running now, by address (memory only, under its own monitor: nothing waits there). */
private val toshiakiPhashFlights = HashMap<String, ToshiakiPhashFlight>()

/** Where the shared fetches run: each is bounded by its own timeouts. */
private val toshiakiPhashScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + AppDispatchers.io)

/** Video originals have no bitmap pHash: register and compare their displayed thumbnail. */
internal fun toshiakiCatalogPhashRequestUrl(item: com.valoser.futacha.shared.model.CatalogItem): String? =
    toshiakiPhashImageUrl(item.fullImageUrl, item.thumbnailUrl)

/**
 * The address whose image hash stands for a post's media: the original, or for a video its thumbnail (a video is no
 * bitmap). The catalog, the threads and the gallery of every mode follow this one rule; before, the threads and the
 * gallery sent a video's address to the bitmap decode, which downloaded it, failed, and did so again on every open.
 */
internal fun toshiakiPhashImageUrl(original: String?, thumbnail: String?): String? {
    val image = original?.takeIf { it.isNotBlank() }
    val small = thumbnail?.takeIf { it.isNotBlank() && !isCompatVideoMediaUrl(it) }
    return if (image != null && isCompatVideoMediaUrl(image)) small else image ?: small
}

/** A video's address was asked for an image hash with no thumbnail to stand for it: nothing is downloaded. */
internal class NoImageHashOfAVideo : IllegalArgumentException("動画の画像は比べられません")

/** Resolve a missing guessed original through the existing thread head; no extension probing. */
internal suspend fun resolveCompatCatalogPhashUrl(thumbnail: String?, fetchOriginal: suspend () -> String?): String? {
    val original = try { fetchOriginal() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) {
        if (error.statusCodeOrNull() !in setOf(404, 410)) throw error
        null
    }
    return if (original.isNullOrBlank() || isCompatVideoMediaUrl(original)) thumbnail else original
}

internal suspend fun fetchCompatImagePhash(
    httpClient: FutachaHttp,
    url: String,
    fallbackImageUrl: String? = null,
    cachedImageLoader: coil3.ImageLoader? = null,
    resolveMissingUrl: (suspend () -> String?)? = null
): Result<String> = runSuspendCatchingPreservingCancellation {
    // A video is never downloaded for a bitmap hash: its thumbnail (the fallback) stands for it, or nothing does.
    if (isCompatVideoMediaUrl(url)) {
        val image = toshiakiPhashImageUrl(url, fallbackImageUrl) ?: throw NoImageHashOfAVideo()
        return@runSuspendCatchingPreservingCancellation fetchCompatImagePhash(httpClient, image, cachedImageLoader = cachedImageLoader).getOrThrow()
    }
    toshiakiPhashCacheMutex.withLock { toshiakiPhashCache[url] }
        ?.let { return@runSuspendCatchingPreservingCancellation it }
    // One fetch per address at a time, shared by every caller that asks while it runs, and no lock held over the disk or
    // the network (LockIoArchitectureTest): a per-address Mutex was held across the cached read, the download (up to 16 MB)
    // and the decode, while callers waited under their own 3 s limit. The fetch is stopped once the last caller waiting for
    // it gives up (each caller is counted in and out once), so nothing is left running for nobody; its answer is
    // remembered when it is a hash.
    // A fetch made here starts only if it is the one put on the map (outside the monitor: nothing runs under it).
    val candidate = ToshiakiPhashFlight(
        toshiakiPhashScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) { fetchCompatImagePhashOnce(httpClient, url, cachedImageLoader) }
    )
    val flight = synchronized(toshiakiPhashFlights) {
        val running = toshiakiPhashFlights.getOrPut(url) { candidate }
        running.waiters++
        running
    }
    if (flight === candidate) {
        candidate.answer.invokeOnCompletion {
            synchronized(toshiakiPhashFlights) { if (toshiakiPhashFlights[url] === candidate) toshiakiPhashFlights.remove(url) }
        }
        val _ = candidate.answer.start() // true: it was made lazy just above
    } else {
        candidate.answer.cancel() // never started: nothing of it runs
    }
    val primary = try {
        flight.answer.await()
    } finally {
        // The last caller out takes the fetch off the map at once (a new caller starts a fresh one) and stops it.
        val nobodyWaits = synchronized(toshiakiPhashFlights) {
            (--flight.waiters == 0).also { last -> if (last && toshiakiPhashFlights[url] === flight) toshiakiPhashFlights.remove(url) }
        }
        if (nobodyWaits && !flight.answer.isCompleted) flight.answer.cancel()
    }
    primary.getOrNull()?.let { return@runSuspendCatchingPreservingCancellation it }
    val failure = primary.exceptionOrNull() ?: error("no hash and no failure")
    // The fallbacks are fetched by this caller with its own addresses (each a fetch of its own: two requests whose
    // addresses cross never wait for each other, audit D4).
    if (!failure.isMissingCompatPhashImage() || (resolveMissingUrl == null && fallbackImageUrl.isNullOrBlank())) throw failure
    val phash = withTimeout(TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS) {
        // Catalog thumbnails are JPEG even when the original is PNG/GIF. Ask the
        // existing thread-head resolver for its actual attachment; never guess extensions.
        val confirmed = resolveMissingUrl?.invoke()?.takeIf { it.isNotBlank() && it != url }
        var missingFailure = failure
        if (confirmed != null) {
            val result = fetchCompatImagePhash(httpClient, confirmed, cachedImageLoader = cachedImageLoader)
            result.getOrNull()?.let { return@withTimeout it }
            missingFailure = result.exceptionOrNull() ?: failure
            if (!missingFailure.isMissingCompatPhashImage()) throw missingFailure
        }
        // The thread can survive a deleted attachment. Try its thumbnail exactly
        // once, including when the confirmed JPEG was the already-failed URL.
        val thumbnail = fallbackImageUrl?.takeIf { it.isNotBlank() && it != url && it != confirmed }
            ?: throw missingFailure
        fetchCompatImagePhash(httpClient, thumbnail, cachedImageLoader = cachedImageLoader).getOrThrow()
    }
    rememberCompatPhash(url, phash)
    phash
}

/** The hash of [url] (from the memory cache, the image cache, or a download), remembered when found; one per address. */
private suspend fun fetchCompatImagePhashOnce(
    httpClient: FutachaHttp,
    url: String,
    cachedImageLoader: coil3.ImageLoader?,
): Result<String> {
    toshiakiPhashFetchesRunning.incrementAndGet()
    try {
        return fetchCompatImagePhashOnceCounted(httpClient, url, cachedImageLoader)
    } finally {
        toshiakiPhashFetchesRunning.decrementAndGet()
    }
}

private suspend fun fetchCompatImagePhashOnceCounted(
    httpClient: FutachaHttp,
    url: String,
    cachedImageLoader: coil3.ImageLoader?,
): Result<String> {
    toshiakiPhashCacheMutex.withLock { toshiakiPhashCache[url] }?.let { return Result.success(it) }
    val hashResult = runSuspendCatchingPreservingCancellation hash@{
            val cachedHash = withTimeout(TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS) {
                readCompatCachedImageBytes(httpClient, cachedImageLoader, url, TOSHIAKI_PHASH_MAX_IMAGE_BYTES.toInt())
                    ?.let { computeCompatImagePhashFromBytes(it) }
            }
            if (cachedHash != null) return@hash cachedHash
            val bytes = downloadPictureForHash(httpClient, url)
            requireNotNull(computeCompatImagePhashFromBytes(bytes)) { "画像をデコードできませんでした" }
        }
    hashResult.getOrNull()?.let { phash -> rememberCompatPhash(url, phash) } // a failure is returned to the callers
    return hashResult
}

private suspend fun downloadPictureForHash(httpClient: FutachaHttp, url: String): ByteArray {
            val bytes = withinTimeFromTheCall(AppDispatchers.io, TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS) {
                // Streamed so the 16 MB limit applies while receiving.
                httpClient.get(url) { response ->
                    if (!response.isSuccess) throw ToshiakiPhashHttpException(response.status)
                    val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    require(contentLength == null || contentLength <= TOSHIAKI_PHASH_MAX_IMAGE_BYTES) {
                        "画像が大きすぎます"
                    }
                    readBoundedHttpResponseBytes(
                        response = response, statuses = BodyStatuses.SuccessOnly,
                        maxBytes = TOSHIAKI_PHASH_MAX_IMAGE_BYTES.toInt(),
                        totalTimeoutMillis = TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS
                    )
                }
            } ?: error(TOSHIAKI_MEDIA_INFO_TIMED_OUT)
            require(bytes.size.toLong() <= TOSHIAKI_PHASH_MAX_IMAGE_BYTES) { "画像が大きすぎます" }
            return bytes
}

/**
 * The hashes of the trimmed forms of the picture whose hash is [whole], for the rule being registered: read again from
 * the image cache, or fetched. [urls] are where it may be (the picture, then its thumbnail). Only a picture that is the
 * one [whole] was made from counts, told by its own hash. Empty when it cannot be read: the rule then has the whole hash
 * alone, as every rule had before, so a failure here never stops a registration.
 */
internal suspend fun fetchTrimmedPictureHashes(
    httpClient: FutachaHttp,
    whole: String,
    urls: List<String?>,
    cachedImageLoader: coil3.ImageLoader? = null
): List<String> {
    val same = com.valoser.futacha.shared.classic.SimilarPictures.of(listOf(whole), com.valoser.futacha.shared.classic.ClassicImagePhash.DEFAULT_THRESHOLD)
    for (url in urls.filterNotNull().filter { it.isNotBlank() && !isCompatVideoMediaUrl(it) }.distinct()) {
        val made = runSuspendCatchingPreservingCancellation {
            val cached = withTimeoutOrNull(TOSHIAKI_MEDIA_INFO_TIMEOUT_MILLIS) {
                readCompatCachedImageBytes(httpClient, cachedImageLoader, url, TOSHIAKI_PHASH_MAX_IMAGE_BYTES.toInt())
            }
            cached?.let { computeRegisteredPictureHashes(it) } ?: computeRegisteredPictureHashes(downloadPictureForHash(httpClient, url))
        }.getOrNull() ?: continue // no trimmed forms from here: the next address, or none
        if (same.matches(made.whole)) return made.trimmed
    }
    return emptyList()
}

private class ToshiakiPhashHttpException(val statusCode: Int) : IllegalStateException("HTTP $statusCode")

private suspend fun rememberCompatPhash(url: String, phash: String) {
    toshiakiPhashCacheMutex.withLock {
        toshiakiPhashCache[url] = phash
        while (toshiakiPhashCache.size > TOSHIAKI_PHASH_CACHE_MAX_ENTRIES) {
            val iterator = toshiakiPhashCache.entries.iterator()
            if (iterator.hasNext()) {
                val _ = iterator.next()
                iterator.remove()
            }
        }
    }
}

private fun Throwable.isMissingCompatPhashImage(): Boolean =
    this is ToshiakiPhashHttpException && (statusCode == 404 || statusCode == 410)

private val toshiakiPhashFetchesRunning = java.util.concurrent.atomic.AtomicInteger()

/** Number of hash downloads whose work is still running (stopped ones are gone), for tests. */
internal fun toshiakiPhashFetchesRunningForTest(): Int = toshiakiPhashFetchesRunning.get()

/** Number of hash fetches running now, for tests. */
internal fun toshiakiPhashRequestLockCountForTest(): Int = synchronized(toshiakiPhashFlights) { toshiakiPhashFlights.size }

internal fun formatCompatMediaByteSize(bytes: Long?): String = when {
    bytes == null -> "不明"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB ($bytes bytes)"
    else -> {
        val unit = 1024L * 1024L
        val whole = bytes / unit
        val decimal = (bytes % unit) * 10L / unit
        "$whole.$decimal MB ($bytes bytes)"
    }
}

/** reference app 18-20 keeps the screen on while the shown video plays; paused, ended or buffering lets it sleep. */
internal fun toshiakiViewerKeepsScreenOn(
    isCurrentPage: Boolean,
    state: com.valoser.futacha.shared.ui.board.VideoPlayerState
): Boolean = isCurrentPage && state.isPlaying

internal const val TOSHIAKI_HIDE_NG_MEDIA_KEY = "compat.viewer.hideNgPostMedia"

/** 連鎖NG：NGで隠したレスを引用するレスも隠す（このアプリの追加。最初はOFF）。 */
internal const val TOSHIAKI_NG_CHAIN_KEY = "compat.thread.ngChain"

internal fun toshiakiNgChainEnabled(preferences: Map<String, String>): Boolean = preferences[TOSHIAKI_NG_CHAIN_KEY] == "ON"

internal const val TOSHIAKI_DRAWER_RETURN_AT_BOTTOM_KEY = "compat.control.drawerReturnAtBottom"

/** [posts] without those the rules other than the picture ones hide; the picture rules and 連鎖NG are [collectToshiakiShownMedia]'s. */
internal suspend fun filterCompatNgMediaPosts(
    posts: List<com.valoser.futacha.shared.classic.ClassicPostSnapshot>,
    enabled: Boolean,
    rules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    tab: com.valoser.futacha.shared.classic.ClassicTab,
): List<com.valoser.futacha.shared.classic.ClassicPostSnapshot> {
    if (!enabled || rules.isEmpty()) return posts
    val postRules = rules.filterNot {
        it.kind == com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE ||
            it.kind == com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE_PHASH
    }
    if (postRules.isEmpty()) return posts
    return withContext(AppDispatchers.parsing) {
        val index = com.valoser.futacha.shared.classic.buildCompatThreadNgRuleIndex(postRules, tab.key, tab.boardKey)
        com.valoser.futacha.shared.classic.filterCompatThreadPosts(posts, true, index)
    }
}
