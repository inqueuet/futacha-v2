package com.valoser.futacha.shared.media
import com.valoser.futacha.shared.util.FUTABA_COMPAT_IMAGE_EXTENSIONS
import com.valoser.futacha.shared.util.FUTABA_COMPAT_VIDEO_EXTENSIONS

internal enum class FutabaMediaKind {
    IMAGE,
    VIDEO,
    UNSUPPORTED
}

internal fun mediaFileExtension(value: String?): String {
    val clean = value.orEmpty()
        .trim()
        .substringBefore('#')
        .substringBefore('?')
    return clean.substringAfterLast('/', clean)
        .substringAfterLast('.', "")
        .lowercase()
}

internal fun classifyFutabaMedia(
    value: String?,
    contentType: String? = null
): FutabaMediaKind {
    val extension = mediaFileExtension(value)
    return when {
        extension in FUTABA_COMPAT_VIDEO_EXTENSIONS -> FutabaMediaKind.VIDEO
        extension in FUTABA_COMPAT_IMAGE_EXTENSIONS -> FutabaMediaKind.IMAGE
        contentType?.substringBefore(';')?.trim()?.lowercase()?.let { it.startsWith("video/") } == true ->
            FutabaMediaKind.VIDEO
        contentType?.substringBefore(';')?.trim()?.lowercase()?.let { it.startsWith("image/") } == true ->
            FutabaMediaKind.IMAGE
        else -> FutabaMediaKind.UNSUPPORTED
    }
}

internal fun isFutabaImageExtension(extension: String?): Boolean =
    extension?.lowercase() in FUTABA_COMPAT_IMAGE_EXTENSIONS

internal fun isFutabaVideoExtension(extension: String?): Boolean =
    extension?.lowercase() in FUTABA_COMPAT_VIDEO_EXTENSIONS
