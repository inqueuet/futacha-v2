package com.valoser.futacha.shared.util

/**
 * Media formats accepted by the current Futaba posting forms.
 *
 * Keep this list in one place.  The compatibility client used to have a
 * separate list in the HTML parser, post picker, inline-link parser and
 * viewer, which made PNG/WebP/GIF behave differently depending on where a
 * media URL was encountered.
 */
internal val FUTABA_IMAGE_EXTENSIONS: Set<String> =
    setOf("gif", "jpg", "jpeg", "jpe", "png", "webp")

internal val FUTABA_VIDEO_EXTENSIONS: Set<String> =
    setOf("webm", "mp4")

/** Formats found in older archives and external Futaba-compatible uploaders. */
internal val FUTABA_COMPAT_IMAGE_EXTENSIONS: Set<String> =
    FUTABA_IMAGE_EXTENSIONS + setOf("bmp", "apng", "avif")

internal val FUTABA_COMPAT_VIDEO_EXTENSIONS: Set<String> =
    FUTABA_VIDEO_EXTENSIONS + setOf("m4v", "mov", "mkv", "avi", "ts", "flv")

internal val FUTABA_COMPAT_MEDIA_EXTENSIONS: Set<String> =
    FUTABA_COMPAT_IMAGE_EXTENSIONS + FUTABA_COMPAT_VIDEO_EXTENSIONS

/** Regex fragment for every media extension accepted by parser/viewer code. */
internal val FUTABA_COMPAT_MEDIA_EXTENSION_PATTERN: String =
    FUTABA_COMPAT_MEDIA_EXTENSIONS
        .sortedByDescending { it.length }
        .joinToString("|") { Regex.escape(it) }

/** A full file's kind from its address or saved path alone (a download that did not happen has no file to tell). */
internal fun savedFullFileKind(urlOrPath: String): com.valoser.futacha.shared.model.FileType {
    val extension = urlOrPath.substringBefore('#').substringBefore('?').substringAfterLast('.', "")
        .takeIf { it.length in 3..4 }.orEmpty().lowercase()
    return if (extension in FUTABA_COMPAT_VIDEO_EXTENSIONS) com.valoser.futacha.shared.model.FileType.VIDEO
    else com.valoser.futacha.shared.model.FileType.FULL_IMAGE
}
