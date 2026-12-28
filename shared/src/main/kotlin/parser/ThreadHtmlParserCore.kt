package com.valoser.futacha.shared.parser

import com.valoser.futacha.shared.model.ThumbnailSize
import com.valoser.futacha.shared.text.REGEX_WORD
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.FUTABA_COMPAT_VIDEO_EXTENSIONS
import com.valoser.futacha.shared.util.FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN
import com.valoser.futacha.shared.media.mediaFileExtension
import com.valoser.futacha.shared.parser.normalizeFutabaArchiveApuViewLabelHtml
import com.valoser.futacha.shared.util.replaceHtmlBreakTags
import com.valoser.futacha.shared.util.stripHtmlTagsLinear
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.text.concatToString
import kotlin.time.ExperimentalTime

/**
 * Minimal-yet-robust parser that understands Futaba thread markup.
 *
 * The implementation intentionally keeps dependencies out of the multiplatform source-set and
 * instead relies on lightweight regular expressions that have been verified against the captures
 * checked into `/example/thread.txt`.
 *
 * FIX: パフォーマンス最適化の実装詳細
 *
 * ## 実装済みの最適化：
 * 1. ReDoS攻撃防止
 *    - すべての正規表現に長さ制限を追加（[^>]{0,200}など）
 *    - MAX_HTML_SIZE = 20MB制限
 *    - 時間では打ち切らない（遅い端末だけレスや引用が欠けた）。大きさと数の上限、キャンセルで終わる
 *
 * 2. メモリ最適化
 *    - 正規表現のプリコンパイル（ループ外で定義）
 *    - MAX_SINGLE_BLOCK_SIZE = 300KB（ブロックサイズ制限）
 *    - 不要な文字列コピーの最小化
 *
 * 3. スレッド最適化
 *    - AppDispatchers.parsingで専用スレッド実行（並列度2）
 *    - キャンセルチェック（ensureActive）の適切な配置
 *
 * 4. アルゴリズム最適化
 *    - indexOfを優先使用（正規表現より高速）
 *    - 不要な正規表現マッチの回避
 *    - 早期リターンによる無駄な処理の削減
 *
 * ## 今後の改善案：
 * - HTML文字列の正規化処理の最適化（現在はコピーを作成）
 * - チャンク処理による段階的パース
 * - 正規表現の代わりに状態機械ベースのパーサー
 */
@OptIn(ExperimentalTime::class)
internal object ThreadHtmlParserCore {
    private const val TAG = "ThreadHtmlParserCore"
    private const val DEFAULT_BASE_URL = "https://www.example.com"
    private const val MAX_HTML_SIZE = 20 * 1024 * 1024
    private const val MAX_CHUNK_SIZE = 200_000 // Process HTML in chunks to prevent ReDoS
    // Lines read and posts matched for the quote links; 1000 replies take some tens of thousands.
    private const val MAX_REFERENCE_WORK = 20_000_000L
    private const val MAX_SINGLE_BLOCK_SIZE = 300_000 // FIX: 500KB→300KBに削減してより早く異常を検出
    private const val MAX_PARTIAL_MATCH_SCAN_LINES = 300
    private val TRUSTED_CANONICAL_HOST_SUFFIXES = setOf("2chan.net", "inqueuet.com")

    // FIX: ReDoS対策 - [^>]+に長さ制限を追加
    private val canonicalRegex = Regex(
        pattern = "<link[^>]{1,500}rel=['\"]canonical['\"][^>]{1,500}href=['\"]([^'\"]+)['\"]",
        option = RegexOption.IGNORE_CASE
    )
    private val canonicalIdRegex = Regex("/res/(\\p{Nd}+)\\.htm")
    private val dataResRegex = Regex("data-res=['\"]?(\\p{Nd}+)")
    private val boardTitleRegex = Regex(
        pattern = "<span[${REGEX_SPACE}]+id=['\"]tit['\"]>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val spanEndRegex = Regex(
        pattern = "</span>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FIX: ReDoS対策 - [^>]*に長さ制限を追加（最大500文字）
    private val expireRegex = Regex(
        pattern = "<span(?=[^>]{0,500}(?:id=['\"]?contdisp['\"]?|class=['\"]?cntd['\"]?))[^>]{0,500}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // may 1449244111: Futaba marks a thread about to fall with a red bold 「このスレは古いので、もうすぐ消えます。」.
    private val expiringSoonRegex = Regex(
        pattern = "<font[^>]{0,200}><b>[^<]{0,80}もうすぐ消えます[^<]{0,20}</b></font>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val deletedNoticeRegex = Regex(
        pattern = "<span[${REGEX_SPACE}]+id=['\"]?ddel['\"]?>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val brEndRegex = Regex(
        pattern = "<br[${REGEX_SPACE}]*/?>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FIX: ReDoS対策 - [^>]*に長さ制限を追加
    private val tableRegex = Regex(
        pattern = "<table(?![A-Za-z0-9_])[^>]{0,500}(?<![A-Za-z0-9_])border[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"]?0['\"]?[^>]{0,500}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val tableEndRegex = Regex(
        pattern = "</table>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FIX: ReDoS対策 - [^>]*に長さ制限を追加
    private val blockquoteRegex = Regex(
        pattern = "<blockquote[^>]{0,200}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val blockquoteEndRegex = Regex(
        pattern = "</blockquote>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FIX: ReDoS対策 - [^>]*に長さ制限を追加
    private val postIdRegex = Regex(
        pattern = "<span(?=[^>]{0,200}class=['\"]?cno['\"]?)[^>]{0,200}>[${REGEX_SPACE}]*No\\.?[${REGEX_SPACE}]*(\\p{Nd}+)",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FIX: ReDoS対策 - [^>]*に長さ制限を追加
    private val orderRegex = Regex(
        pattern = "<span(?=[^>]{0,200}class=['\"]?rsc['\"]?)[^>]{0,200}>(\\p{Nd}+)",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FIX: ReDoS対策 - [^>]+に長さ制限を追加
    private val srcLinkRegex = Regex(
        pattern = "<a[^>]{1,500}href=['\"]([^'\"]*/src/[^'\"]+)['\"][^>]{0,300}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FTBucket stores captured media below relative img/ and thumb/ paths,
    // unlike a live Futaba page which normally exposes /src/ URLs.
    private val anyMediaLinkRegex = Regex(
        pattern = "<a[^>]{1,500}href=['\"]([^'\"]+\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN)(?:[?#][^'\"]*)?)['\"][^>]{0,300}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FIX: ReDoS対策 - [^>]+に長さ制限を追加
    private val thumbImgRegex = Regex(
        pattern = "<img[^>]{1,500}src=['\"]([^'\"]*/thumb/[^'\"]+)['\"][^>]{0,300}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val anyMediaImgRegex = Regex(
        pattern = "<img[^>]{1,500}src=['\"]([^'\"]+\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN)(?:[?#][^'\"]*)?)['\"][^>]{0,300}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val mediaImgTagRegex = Regex(
        pattern = "<img(?![A-Za-z0-9_])[^>]{0,1500}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val widthAttrRegex = Regex(
        pattern = "(?<![A-Za-z0-9_])width[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"]?(\\p{Nd}+)['\"]?",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val heightAttrRegex = Regex(
        pattern = "(?<![A-Za-z0-9_])height[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"]?(\\p{Nd}+)['\"]?",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // Futaba states the original's size as the thumbnail's alt text: alt="78559 B".
    private val fileSizeAltRegex = Regex(
        pattern = "(?<![A-Za-z0-9_])alt[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"](\\p{Nd}{1,12})[${REGEX_SPACE}]*B['\"]",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val mailRegex = Regex(
        pattern = "<a[${REGEX_SPACE}]+[^>]{0,500}href=['\"]mailto:([^'\"]{0,500})['\"][^>]{0,500}>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val ISOLATION_NOTICE_TEXT = com.valoser.futacha.shared.model.PostDeletionKind.ISOLATED.notice
    // FIX: ReDoS対策 - 非貪欲量指定子を使用
    private val saidaneRegex = Regex(
        pattern = "<a[${REGEX_SPACE}]+[^>]{0,200}?class=['\"]?sod['\"]?[^>]{0,200}?>([^<]{1,500}?)</a>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val posterIdRegex = Regex("ID:[^${REGEX_SPACE}<]+")
    // Only a Latin word ending in "no" (casino2, piano 3) is excluded: Japanese
    // text directly before the reference (これNo.123, レスNo.123) is still a reference.
    private val noReferenceRegex = Regex("(?<![A-Za-z\\u00C0-\\u024F\\p{N}_])No\\.?[${REGEX_SPACE}]*(\\p{Nd}+)", RegexOption.IGNORE_CASE)
    private val leadingNumberRegex = Regex("^(\\p{Nd}+)")
    private val idReferenceRegex = Regex("ID:[^${REGEX_SPACE}>]+")
    private val videoExtensions = FUTABA_COMPAT_VIDEO_EXTENSIONS
    private const val MIN_PARTIAL_MATCH_LENGTH = 6
    private val mediaFilenameRegex = Regex(
        pattern = "([A-Za-z0-9._-]+\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val uploaderMediaFilenameRegex = Regex(
        pattern = "(?<![A-Za-z0-9._/-])((?:fu\\p{Nd}+|f\\p{Nd}+)\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))(?![A-Za-z0-9._-])",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    // FIX: 正規表現の再コンパイル防止 - 関数内で毎回生成されていたパターンをトップレベルに移動
    // Matched only inside a tag: post text is HTML-escaped, so a body, name or
    // subject that merely reads "class=deleted" has no '<' before it.
    private val deletedRegex = Regex(
        pattern = "<[A-Za-z][^<>]{0,500}?[${REGEX_SPACE}]class[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"]?deleted(?![${REGEX_WORD}-])",
        option = RegexOption.IGNORE_CASE
    )
    // Server notices are red <font> markup (like deletedNoticeMarkupRegex); typed
    // text with the same wording is plain, escaped body text.
    private val isolationNoticeMarkupRegex = Regex(
        pattern = "^[${REGEX_SPACE}]*<font[${REGEX_SPACE}]+[^<>]{0,200}color[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"]?#ff0000['\"]?[^<>]{0,200}>[${REGEX_SPACE}]*$ISOLATION_NOTICE_TEXT[${REGEX_SPACE}]*</font>",
        option = RegexOption.IGNORE_CASE
    )
    private val deletedNoticeMarkupRegex = Regex(
        pattern = "<font[${REGEX_SPACE}]+[^>]{0,200}color[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"]?#ff0000['\"]?[^>]{0,200}>[${REGEX_SPACE}]*(?:${com.valoser.futacha.shared.model.siteRemovalNotices.joinToString("|")})[${REGEX_SPACE}]*</font>",
        options = setOf(RegexOption.IGNORE_CASE)
    )
    private val whitespaceRegex = Regex("[${REGEX_SPACE}]+")
    private val opContainerStartRegex = Regex(
        "<(?:(?:div)|(?:span))[${REGEX_SPACE}]+class=['\"]thre['\"][^>]*>",
        RegexOption.IGNORE_CASE
    )
    // FIX: よく使われるクラス名のRegexをキャッシュして再生成を防止
    // FIX: ReDoS対策 - [^>]*に長さ制限を追加（最大200文字）
    private val CLASS_REGEX_MAP = mapOf(
        "csb" to Regex("<span[^>]{0,200}class=(?:['\"])?csb(?:['\"])?[^>]{0,200}>", RegexOption.IGNORE_CASE),
        "cnm" to Regex("<span[^>]{0,200}class=(?:['\"])?cnm(?:['\"])?[^>]{0,200}>", RegexOption.IGNORE_CASE),
        "cnw" to Regex("<span[^>]{0,200}class=(?:['\"])?cnw(?:['\"])?[^>]{0,200}>", RegexOption.IGNORE_CASE)
    )

    // FIX: サスペンド関数に変更し、必ずバックグラウンドで実行
    suspend fun parseThread(html: String, baseUrl: String? = null): ThreadPage =
        parseThread(html, baseUrl, MAX_REFERENCE_WORK)

    /** [maxReferenceWork] is the limit of the work on the quote links; a test passes a small one to run out of it. */
    internal suspend fun parseThread(html: String, baseUrl: String?, maxReferenceWork: Long): ThreadPage =
        kotlinx.coroutines.withContext(AppDispatchers.parsing) {
            require(html.length <= MAX_HTML_SIZE) { "HTML size exceeds maximum allowed size of $MAX_HTML_SIZE bytes" }
            val context = kotlinx.coroutines.currentCoroutineContext()
            parseThreadHere(html, baseUrl, ThreadReferenceWork(maxReferenceWork) { context.ensureActive() })
        }

    private suspend fun parseThreadHere(
        html: String,
        fallbackBaseUrl: String?,
        referenceWork: ThreadReferenceWork
    ): ThreadPage {
        return try {
            val normalized = normalizeLineBreaksIfNeeded(html)
            val canonical = sanitizeCanonicalUrl(
                canonicalRegex.find(normalized)?.groupValues?.getOrNull(1)
            )
            val baseUrl = resolveThreadMediaBaseUrl(canonical, fallbackBaseUrl)

            // Extract threadId with better error handling
            val threadId = runCatching {
                canonical?.let { canonicalIdRegex.find(it)?.groupValues?.getOrNull(1) }
                    ?: dataResRegex.find(normalized)?.groupValues?.getOrNull(1)
                    ?: postIdRegex.find(normalized)?.groupValues?.getOrNull(1)
                    ?: ""
            }.getOrElse {
                Logger.w(TAG, "Failed to extract threadId: ${it.message}")
                ""
            }

            val boardTitle = extractBetween(normalized, boardTitleRegex, spanEndRegex)
                ?.let(::stripTags)
                ?.trim()
            val expiresAt = if (expiringSoonRegex.containsMatchIn(normalized)) {
                FUTABA_EXPIRING_SOON_LABEL
            } else {
                extractBetween(normalized, expireRegex, spanEndRegex)
                    ?.let(::stripTags)
                    ?.trim()
            }
            val deletedNotice = extractBetween(normalized, deletedNoticeRegex, brEndRegex)
                ?.let(::stripTags)
                ?.replace(whitespaceRegex, "")
                ?.trim()

            val posts = mutableListOf<Post>()
            val firstReplyIndex = tableRegex.find(normalized)?.range?.first ?: -1
            val opBlock = extractOpBlock(normalized, firstReplyIndex)
            opBlock?.let { parsePostBlock(it, baseUrl, isOp = true)?.let(posts::add) }

            var isTruncated = false
            var truncationReason: String? = null

            if (firstReplyIndex != -1) {
                val replyResult = parseThreadReplyBlocks(
                    repliesHtml = normalized,
                    initialSearchStart = firstReplyIndex,
                    config = ThreadReplyParsingConfig(
                        tag = TAG,
                        maxChunkSize = MAX_CHUNK_SIZE,
                        maxSingleBlockSize = MAX_SINGLE_BLOCK_SIZE,
                        maxIterations = 2000,
                        maxPosts = 3000,
                        tableRegex = tableRegex,
                        tableEndRegex = tableEndRegex
                    ),
                    parsePostBlock = { block ->
                        parsePostBlock(block, baseUrl, isOp = false)
                    }
                )
                posts += replyResult.posts
                isTruncated = replyResult.isTruncated
                truncationReason = replyResult.truncationReason
            }

            // FIX: Build references and counts in a single pass to reduce CPU usage
            val referenceData = buildReferencesAndCounts(posts, referenceWork)
            if (!referenceData.complete) {
                // Every post was read; only some quote links are missing, which is not a page cut short (L103: a
                // complete thread was fetched again for supplements and labelled as partial). Nothing is shown for it.
                Logger.w(TAG, "Reference rebuild went over its work limit; posts are complete")
            }
            val postsWithReferences = posts.map { post ->
                post.copy(
                    referencedCount = referenceData.counts[post.id] ?: 0,
                    quoteReferences = referenceData.references[post.id].orEmpty(),
                    quoteReferencesParsed = true
                )
            }

            // A 200 page without any thread structure (maintenance, congestion, captive portal) must not
            // become a successful empty thread: callers would overwrite the cached thread with it.
            if (postsWithReferences.isEmpty() &&
                firstReplyIndex == -1 &&
                !opContainerStartRegex.containsMatchIn(normalized) &&
                !postIdRegex.containsMatchIn(normalized) &&
                !dataResRegex.containsMatchIn(normalized) &&
                !normalized.contains("<blockquote", ignoreCase = true)
            ) {
                throw ParserException("スレッドのHTMLとして読めませんでした（メンテナンスや混雑中のページの可能性があります）")
            }

            val resolvedThreadId = if (threadId.isNotBlank()) threadId else postsWithReferences.firstOrNull()?.id.orEmpty()
            ThreadPage(
                threadId = resolvedThreadId,
                boardTitle = boardTitle,
                expiresAtLabel = expiresAt,
                deletedNotice = deletedNotice,
                posts = postsWithReferences,
                isTruncated = isTruncated,
                truncationReason = truncationReason,
                quoteReferencesComplete = referenceData.complete
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            // FIX: キャンセル例外は再スロー
            throw e
        } catch (e: ParserException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to parse thread HTML", e)
            throw ParserException("Failed to parse thread HTML", e)
        }
    }

    private fun normalizeLineBreaksIfNeeded(html: String): String {
        if (!html.contains('\r')) return html
        return html.replace("\r\n", "\n").replace('\r', '\n')
    }

    fun extractOpImageUrl(html: String, baseUrl: String? = null): String? {
        if (html.isBlank()) return null
        val normalized = normalizeLineBreaksIfNeeded(html)
        val canonical = sanitizeCanonicalUrl(
            canonicalRegex.find(normalized)?.groupValues?.getOrNull(1)
        )
        val resolvedBaseUrl = resolveThreadMediaBaseUrl(canonical, baseUrl)
        val primaryUrl = srcLinkRegex.find(normalized)
            ?.groupValues
            ?.getOrNull(1)
            ?.let { resolveUrl(it, resolvedBaseUrl) }
        if (primaryUrl != null && isVideoUrl(primaryUrl)) {
            val thumbUrl = thumbImgRegex.find(normalized)
                ?.groupValues
                ?.getOrNull(1)
                ?.let { resolveUrl(it, resolvedBaseUrl) }
            return thumbUrl ?: primaryUrl
        }
        return primaryUrl
    }

    private fun isVideoUrl(url: String): Boolean {
        return mediaFileExtension(url) in videoExtensions
    }

    // The patterns are bounded in length and so is the page. No time limit: past 100 ms it gave the post without its text,
    // which a busy phone reached.
    private fun extractBetween(text: String, startRegex: Regex, endRegex: Regex): String? {
        val start = startRegex.find(text) ?: return null
        val end = endRegex.find(text, start.range.last) ?: return null
        val contentStart = start.range.last + 1
        if (contentStart > text.length || end.range.first < contentStart) return null
        return text.substring(contentStart, end.range.first)
    }

    private fun extractOpBlock(html: String, firstReplyIndex: Int): String? {
        // Futaba's live pages traditionally use <div class="thre">, while
        // FTBucket's archived captures use <span class="thre">.  Both are
        // the same OP container; use the first reply table as the boundary so
        // nested spans in the archive cannot terminate the block too early.
        val start = opContainerStartRegex.find(html)?.range?.first ?: -1
        if (start == -1) return null
        val end = if (firstReplyIndex != -1 && firstReplyIndex > start) {
            firstReplyIndex
        } else {
            html.indexOf("</div>", startIndex = start, ignoreCase = true)
                .takeIf { it != -1 }?.plus("</div>".length) ?: html.length
        }
        return html.substring(start, end)
    }

    private suspend fun parsePostBlock(
        block: String,
        baseUrl: String,
        isOp: Boolean
    ): Post? {
        val postId = postIdRegex.find(block)?.groupValues?.getOrNull(1)
            ?: dataResRegex.find(block)?.groupValues?.getOrNull(1)
            ?: return null
        val subject = sanitizeInlineText(block, "csb")
        val author = sanitizeInlineText(block, "cnm")
        val mail = mailRegex.find(block)?.groupValues?.getOrNull(1)
            ?.let(::decodeHtmlEntities)
            ?.trim()
            ?.ifBlank { null }
        val timestampRaw = sanitizeInlineText(block, "cnw")
        val posterId = timestampRaw?.let { posterIdRegex.find(it)?.value }
        val timestamp = timestampRaw.orEmpty()
        val messageHtml = extractBetween(block, blockquoteRegex, blockquoteEndRegex)
            ?.let(::cleanMessageHtml)
            ?.let(::normalizeFutabaArchiveApuViewLabelHtml)
            .orEmpty()
        // An archive can wrap visible media links inside the post body.  They
        // remain tappable inline links, but are not Futaba's structured
        // attachment area.  Searching the whole block promoted quoted links
        // to the current reply's primary image and duplicated uploader media.
        val attachmentBlock = withoutMessageBlock(block)
        val hasDeletedMarker = deletedRegex.containsMatchIn(block)
        val isIsolated = containsIsolationNotice(messageHtml)
        val uploaderMediaUrl = resolveUploaderMediaUrl(messageHtml)
        val imageUrl = (
            srcLinkRegex.find(attachmentBlock)?.groupValues?.getOrNull(1)
                ?: anyMediaLinkRegex.find(attachmentBlock)?.groupValues?.getOrNull(1)
            )?.let { resolveUrl(it, baseUrl) }
            ?: uploaderMediaUrl
        val thumbnailUrl = (
            thumbImgRegex.find(attachmentBlock)?.groupValues?.getOrNull(1)
                ?: anyMediaImgRegex.find(attachmentBlock)?.groupValues?.getOrNull(1)
            )?.let { resolveUrl(it, baseUrl) }
        val thumbnailTag = mediaImgTagRegex.find(attachmentBlock)?.value
        val thumbnailSize = ThumbnailSize.ofThumbnail(
            thumbnailTag?.let { widthAttrRegex.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() },
            thumbnailTag?.let { heightAttrRegex.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
        )
        val imageFileSizeBytes = thumbnailTag
            ?.let { fileSizeAltRegex.find(it)?.groupValues?.getOrNull(1)?.toLongOrNull() }
            ?.takeIf { it > 0 }
        val order = orderRegex.find(block)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: if (isOp) 0 else null
        val saidane = saidaneRegex.find(block)
            ?.groupValues
            ?.getOrNull(1)
            ?.let(::stripTags)
            ?.trim()
            ?.ifBlank { null }
        // Deleted posts are identified by Futaba's structural marker.  A
        // quoted deletion notice is ordinary user content and must not turn
        // the whole reply (including its attachment) into a deleted post.
        // This mirrors the reference app's exact red-notice markup check.
        val isDeleted = hasDeletedMarker ||
            isRemovalNotice(messageHtml)

        return Post(
            id = postId,
            order = order,
            author = author,
            subject = subject,
            timestamp = timestamp,
            posterId = posterId,
            messageHtml = messageHtml,
            imageUrl = imageUrl,
            thumbnailUrl = thumbnailUrl,
            saidaneLabel = saidane,
            isDeleted = isDeleted,
            isIsolated = isIsolated,
            mail = mail,
            thumbnailWidth = thumbnailSize?.width,
            thumbnailHeight = thumbnailSize?.height,
            imageFileSizeBytes = imageFileSizeBytes
        )
    }

    private fun sanitizeInlineText(block: String, className: String): String? {
        // FIX: キャッシュされたRegexを使用
        val startRegex = CLASS_REGEX_MAP[className] ?: return null
        val startMatch = startRegex.find(block) ?: return null

        // FIX: 整数オーバーフロー防止 - Int.MAX_VALUE - 1も弾く
        if (startMatch.range.last >= Int.MAX_VALUE - 1) {
            Logger.w(TAG, "Range overflow in sanitizeInlineText")
            return null
        }

        val contentStartIndex = startMatch.range.last + 1
        val endPattern = "</span>"
        val endIndex = block.indexOf(endPattern, startIndex = contentStartIndex, ignoreCase = true)

        if (endIndex == -1) return null

        val raw = block.substring(contentStartIndex, endIndex)
        val cleaned = decodeHtmlEntities(stripTags(raw)).trim()
        return cleaned.ifBlank { null }
    }

    /** Whether [messageHtml] holds the site's red notice that the post was removed (never the same words typed by someone). */
    internal fun isRemovalNotice(messageHtml: String): Boolean = deletedNoticeMarkupRegex.containsMatchIn(messageHtml)

    private fun cleanMessageHtml(raw: String): String {
        return normalizeLineBreaksIfNeeded(raw).trim()
    }

    private fun withoutMessageBlock(block: String): String {
        val start = blockquoteRegex.find(block) ?: return block
        val end = blockquoteEndRegex.find(block, start.range.last + 1) ?: return block
        return block.removeRange(start.range.first, end.range.last + 1)
    }

    private fun stripTags(value: String): String {
        val normalized = replaceHtmlBreakTags(value, lineBreakReplacement = "\n", paragraphReplacement = "\n")
        return stripHtmlTagsLinear(normalized)
    }

    private fun containsIsolationNotice(messageHtml: String): Boolean {
        if (messageHtml.isBlank()) return false
        if (isolationNoticeMarkupRegex.containsMatchIn(messageHtml)) return true
        // The plain leading line is kept as before: the server's exact notice
        // markup is unverified, and dropping it could hide real isolations.
        val firstLine = decodeHtmlEntities(stripTags(messageHtml))
            .lineSequence()
            .map(String::trim)
            .firstOrNull(String::isNotEmpty)
            ?: return false
        // The server notice is the leading line. A quote starts with '>' and
        // must remain a normal reply.
        return firstLine == ISOLATION_NOTICE_TEXT
    }

    private fun resolveUploaderMediaUrl(messageHtml: String): String? {
        if (messageHtml.isBlank()) return null
        // A quoted reply can contain the previous post's `fu....` filename.
        // Treating that quote as this post's attachment duplicates the media
        // entry and shifts every later gallery/viewer index.  Only an
        // unquoted line is an attachment candidate.
        val messageText = decodeHtmlEntities(stripTags(messageHtml))
            .lineSequence()
            .filterNot { it.trimStart().startsWith(">") }
            .joinToString("\n")
        val fileName = uploaderMediaFilenameRegex.find(messageText)
            ?.groupValues
            ?.getOrNull(1)
            ?.lowercase()
            ?: return null
        val directory = if (fileName.startsWith("fu")) {
            "up2"
        } else {
            "up"
        }
        return "https://dec.2chan.net/$directory/src/$fileName"
    }

    private fun decodeHtmlEntities(value: String): String {
        return HtmlEntityDecoder.decode(value)
    }

    /**
     * オフライン復元など既存の Post リストから引用情報を付け直す用途向け。
     */
    fun rebuildReferences(posts: List<Post>): List<Post> {
        if (posts.isEmpty()) return posts
        val referenceData = buildThreadReferenceData(
            posts = posts,
            config = buildThreadReferenceConfig(ThreadReferenceWork(MAX_REFERENCE_WORK)),
            decodeHtmlEntities = ::decodeHtmlEntities,
            stripTags = ::stripTags
        )
        return posts.map { post ->
            post.copy(
                referencedCount = referenceData.counts[post.id] ?: 0,
                quoteReferences = referenceData.references[post.id].orEmpty(),
                    quoteReferencesParsed = true
            )
        }
    }

    private fun buildReferencesAndCounts(posts: List<Post>, referenceWork: ThreadReferenceWork): ThreadReferenceData {
        return buildThreadReferenceData(
            posts = posts,
            config = buildThreadReferenceConfig(referenceWork),
            decodeHtmlEntities = ::decodeHtmlEntities,
            stripTags = ::stripTags
        )
    }

    private fun resolveUrl(path: String, baseUrl: String): String {
        return when {
            path.startsWith("http://") || path.startsWith("https://") -> path
            path.startsWith("//") -> "${extractScheme(baseUrl)}:$path"
            path.startsWith("/") -> (extractBaseUrl(baseUrl) ?: baseUrl).trimEnd('/') + path
            else -> baseUrl.trimEnd('/') + "/" + path
        }
    }

    private fun resolveThreadMediaBaseUrl(canonicalUrl: String?, fallbackBaseUrl: String?): String {
        val fallback = fallbackBaseUrl?.trim()?.takeIf { it.isNotBlank() }
        if (fallback != null && isInqueuetArchiveUrl(fallback)) {
            return fallback
        }
        return canonicalUrl?.let(::extractBaseUrl)
            ?: fallback
            ?: DEFAULT_BASE_URL
    }

    private fun isInqueuetArchiveUrl(url: String): Boolean {
        val base = extractBaseUrl(url) ?: return false
        val host = base.substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase().trim('.')
        return host == "inqueuet.com" || host.endsWith(".inqueuet.com")
    }

    private fun sanitizeCanonicalUrl(url: String?): String? {
        val candidate = url?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val base = extractBaseUrl(candidate) ?: return null
        val scheme = extractScheme(base)
        if (scheme != "http" && scheme != "https") return null
        val host = base.substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase().trim('.')
        if (host.isBlank()) return null
        val trusted = TRUSTED_CANONICAL_HOST_SUFFIXES.any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
        if (!trusted) return null
        return candidate
    }

    private fun extractScheme(baseUrl: String): String {
        val schemeIndex = baseUrl.indexOf("://")
        if (schemeIndex <= 0) return "https"
        return baseUrl.substring(0, schemeIndex).lowercase()
    }

    private fun extractBaseUrl(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd == -1) return null
        // FIX: 整数オーバーフロー防止
        if (schemeEnd > Int.MAX_VALUE - 3) {
            Logger.w(TAG, "URL scheme position too large, potential overflow")
            return null
        }
        val hostStart = schemeEnd + 3
        // SEC-05 (Gemini 12-07 whole-code audit): the authority also ends at '?', '#' and '\' (a browser and the HTTP
        // client read `https://evil.example?.2chan.net/` as evil.example), and a user-info part is not the host
        // (`https://x.2chan.net:1@evil.example/`). No 2chan or archive address has either, so nothing they use changes.
        val authorityEnd = url.indexOfAny(charArrayOf('/', '?', '#', '\\'), startIndex = hostStart).let { if (it == -1) url.length else it }
        val authority = url.substring(hostStart, authorityEnd).substringAfterLast('@')
        return url.substring(0, hostStart) + authority
    }

    private fun buildThreadReferenceConfig(
        referenceWork: ThreadReferenceWork
    ): ThreadReferenceBuildConfig {
        return ThreadReferenceBuildConfig(
            tag = TAG,
            work = referenceWork,
            maxPartialMatchScanLines = MAX_PARTIAL_MATCH_SCAN_LINES,
            minPartialMatchLength = MIN_PARTIAL_MATCH_LENGTH,
            noReferenceRegex = noReferenceRegex,
            leadingNumberRegex = leadingNumberRegex,
            idReferenceRegex = idReferenceRegex,
            whitespaceRegex = whitespaceRegex,
            mediaFilenameRegex = mediaFilenameRegex
        )
    }
}

/** The short label shown instead of the time when Futaba says the thread is about to fall (as あいもげ does). */
internal const val FUTABA_EXPIRING_SOON_LABEL = "もうすぐ消えます"
