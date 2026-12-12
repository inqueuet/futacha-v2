package com.valoser.futacha.shared.ui.board



internal enum class MediaType {
    Image,
    Video
}

internal fun determineMediaType(url: String): MediaType {
    return parseMediaUrlInfo(url)?.mediaType ?: MediaType.Image
}
