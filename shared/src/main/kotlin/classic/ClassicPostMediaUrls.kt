package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.model.ThumbnailSize
import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.media.FutabaMediaKind
import com.valoser.futacha.shared.media.classifyFutabaMedia
import com.valoser.futacha.shared.util.FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN

internal fun normalizeCompatPostMedia(post: ClassicPostSnapshot): ClassicPostSnapshot {
    // #78: snapshots written by builds before the archive-label fix can
    // survive an upgrade. Normalise the persisted body as it enters every
    // thread/gallery presentation path, not only immediately after a fresh
    // archive response has been fetched.
    val normalizedMessageHtml = normalizeCompatArchiveApuViewLabelHtml(post.messageHtml)
    val normalizedImageUrl = post.imageUrl?.let(::normalizeCompatApuSmallMediaUrl)
    val normalizedThumbnailUrl = post.thumbnailUrl?.let(::normalizeCompatApuSmallMediaUrl)
    val keptSize = ThumbnailSize.ofKept(normalizedThumbnailUrl?.let(::isFutaboardUrl) == true, post.thumbnailWidth, post.thumbnailHeight)
    val sizeWasOriginals = keptSize != null && (keptSize.width != post.thumbnailWidth || keptSize.height != post.thumbnailHeight)
    val normalizedPost = if (
        sizeWasOriginals ||
        normalizedMessageHtml != post.messageHtml ||
        normalizedImageUrl != post.imageUrl ||
        normalizedThumbnailUrl != post.thumbnailUrl
    ) {
        post.copy(
            messageHtml = normalizedMessageHtml,
            imageUrl = normalizedImageUrl,
            thumbnailUrl = normalizedThumbnailUrl,
            thumbnailWidth = if (sizeWasOriginals) keptSize.width else post.thumbnailWidth,
            thumbnailHeight = if (sizeWasOriginals) keptSize.height else post.thumbnailHeight
        )
    } else post
    if (normalizedPost.imageUrl != null) {
        val apuFileName = classicApuSmallMediaFileName(normalizedPost.imageUrl)
        if (apuFileName != null) {
            // Archive pages rewrite uploader links to their own host.  File
            // identity is stable across that rewrite, so canonicalise it before
            // quote filtering and duplicate suppression.
            if (classicApuFileAppearsOnlyInQuote(normalizedPost.messageHtml, apuFileName)) {
                return normalizedPost.copy(imageUrl = null, thumbnailUrl = null)
            }
            val sourceUrl = if (isCompatApuSmallMediaUrl(normalizedPost.imageUrl)) {
                normalizedPost.imageUrl
            } else {
                classicApuSmallSourceUrl(apuFileName)
            }
            val thumbnailUrl = if (classifyFutabaMedia(sourceUrl) == FutabaMediaKind.VIDEO) {
                normalizedPost.thumbnailUrl ?: classicApuSmallThumbnailUrl(sourceUrl)
            } else {
                // Images are decoded directly into the configured thumbnail
                // bounds, matching reference app and avoiding a missing /thumb request.
                null
            }
            return normalizedPost.copy(imageUrl = sourceUrl, thumbnailUrl = thumbnailUrl)
        }
        return normalizedPost
    }
    if (normalizedPost.thumbnailUrl != null) return normalizedPost

    // Cached snapshots created by an older build may have lost the structured
    // attachment fields while retaining the original absolute anchor in the
    // body. Recover every supported image/video URL before rendering the row;
    // otherwise only the older JPG-shaped records appear in the viewer.
    // The kept text: the links below are looked for in the same one.
    val plainMessage = postBodyHtmlFor(normalizedPost.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainTextCached()
    val bodyMediaUrl = classicInlineLinks(normalizedPost.messageHtml)
        .asSequence()
        .filter { link ->
            val lineStart = plainMessage.lastIndexOf('\n', (link.start - 1).coerceAtLeast(0)) + 1
            !plainMessage
                .substring(lineStart, link.start.coerceIn(lineStart, plainMessage.length))
                .trimStart()
                .startsWith(">")
        }
        .map { it.url }
        .firstOrNull {
            classifyFutabaMedia(it) != FutabaMediaKind.UNSUPPORTED &&
                !isCompatApuSmallMediaUrl(it)
        }
    if (bodyMediaUrl != null) {
        return normalizedPost.copy(
            imageUrl = bodyMediaUrl,
            thumbnailUrl = normalizedPost.thumbnailUrl
        )
    }
    val sourceUrl = classicApuSmallSourceUrlFromMessage(normalizedPost.messageHtml) ?: return normalizedPost
    return normalizedPost.copy(
        imageUrl = sourceUrl,
        thumbnailUrl = classicApuSmallThumbnailUrl(sourceUrl)
            .takeIf { classifyFutabaMedia(sourceUrl) == FutabaMediaKind.VIDEO }
    )
}

internal fun normalizeCompatApuSmallMediaUrl(url: String): String {
    val trimmed = url.trim()
    val match = classicApuSmallUrlNormalizer.matchEntire(trimmed) ?: return trimmed
    return "${match.groupValues[1]}/${match.groupValues[2].lowercase()}/" +
        "${match.groupValues[3].lowercase()}/${match.groupValues[4]}"
}

/** True for the legacy あぷ小 / up uploader URLs used by the 参考アプリ. */
internal fun isCompatApuSmallMediaUrl(url: String): Boolean {
    val clean = normalizeCompatApuSmallMediaUrl(url).substringBefore('?').substringBefore('#')
    return ("/up2/src/" in clean || "/up/src/" in clean) &&
        classicApuSmallFileRegex.matches(clean.substringAfterLast('/'))
}

/** Recognise an あぷ小 source by file name even after an archive rewrites its host/path. */
internal fun classicApuSmallMediaFileName(url: String?): String? {
    val fileName = url
        ?.substringBefore('?')
        ?.substringBefore('#')
        ?.substringAfterLast('/')
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?: return null
    return fileName.takeIf(classicApuSmallFileRegex::matches)?.lowercase()
}

internal fun classicApuSmallSourceUrl(fileName: String): String {
    val directory = if (fileName.startsWith("fu", ignoreCase = true)) "up2" else "up"
    return "https://dec.2chan.net/$directory/src/$fileName"
}

/**
 * Build the thumbnail URL used by the legacy viewer for an up/up2 source.
 *
 * The uploader publishes thumbnails as `<source-stem>s.jpg` below `thumb/`,
 * regardless of the source extension.  Keeping the source extension out of
 * this function is intentional: WEBM/MP4 and image uploads share the same
 * thumbnail naming scheme in the reference app.
 */
internal fun classicApuSmallThumbnailUrl(url: String): String? {
    val normalized = normalizeCompatApuSmallMediaUrl(url)
    if (!isCompatApuSmallMediaUrl(normalized)) return null
    val clean = normalized.substringBefore('?').substringBefore('#')
    val slash = clean.lastIndexOf('/')
    if (slash < 0 || !clean.substring(0, slash).endsWith("/src", ignoreCase = true)) return null
    val fileName = clean.substring(slash + 1)
    val dot = fileName.lastIndexOf('.')
    if (dot <= 0) return null
    val thumbnailName = fileName.substring(0, dot) + "s.jpg"
    return clean.substring(0, slash)
        .replace("/src", "/thumb", ignoreCase = true)
        .let { "$it/$thumbnailName" }
}

/** Backward-compatible single-source helper for the primary attachment slot. */
internal fun classicApuSmallSourceUrlFromMessage(messageHtml: String): String? =
    classicApuSmallSourceUrlsFromMessage(messageHtml).firstOrNull()

internal fun classicApuFileAppearsOnlyInQuote(messageHtml: String, fileName: String): Boolean {
    if (fileName.isBlank()) return false
    val normalizedFileName = fileName.lowercase()
    val lines = postBodyHtmlFor(messageHtml, PostTextUse.ON_SCREEN).toCompatPlainTextCached().lineSequence().map(String::lowercase).toList()
    val quoted = lines.any { it.trimStart().startsWith(">") && normalizedFileName in it }
    val unquoted = lines.any { !it.trimStart().startsWith(">") && normalizedFileName in it }
    return quoted && !unquoted
}

internal val classicApuSmallFileRegex = Regex(
    "(?:fu\\p{Nd}+|f\\p{Nd}+)\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN)$",
    RegexOption.IGNORE_CASE
)

internal val classicApuSmallUrlNormalizer = Regex(
    "^(https?://dec\\.2chan\\.net)/(up2?|up)/+(src|thumb)/+(.+)$",
    RegexOption.IGNORE_CASE
)

/** Resolve cached post bodies that contain uploader filenames without anchors. */
internal fun classicApuSmallSourceUrlsFromMessage(messageHtml: String): List<String> {
    // Cached compatibility posts may contain only the filename.  Do not
    // resolve filenames copied into `>` quote lines: they belong to the
    // quoted post and must not become a second gallery item for this post.
    val plainMessage = messageHtml
        .replace(classicHtmlBreakRegex, "\n")
        .replace(classicBoundedHtmlTagRegex, "")
        .replace(classicEncodedGreaterThanRegex, ">")
    val unquotedMessage = plainMessage.lineSequence()
        .filterNot { it.trimStart().startsWith(">") }
        .joinToString("\n")
    return classicApuSmallBareFileRegex.eachMatch(unquotedMessage)
        .mapNotNull { it.groupValues.getOrNull(1) }
        .distinct()
        .map(::classicApuSmallSourceUrl)
        .toList()
}

internal val classicApuSmallBareFileRegex = Regex(
    "(?:^|[^A-Za-z0-9])((?:fu\\p{Nd}+|f\\p{Nd}+)\\.(?:$FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN))(?![A-Za-z0-9])",
    RegexOption.IGNORE_CASE
)

internal val classicHtmlBreakRegex = Regex("<br[${REGEX_SPACE}]*/?>", RegexOption.IGNORE_CASE)

internal val classicBoundedHtmlTagRegex = Regex("<[^>]{0,500}>", RegexOption.IGNORE_CASE)

internal val classicEncodedGreaterThanRegex = Regex("&#x?3e;|&gt;", RegexOption.IGNORE_CASE)
