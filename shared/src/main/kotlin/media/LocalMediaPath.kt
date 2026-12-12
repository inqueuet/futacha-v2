package com.valoser.futacha.shared.media

import com.valoser.futacha.shared.network.url.decodeURLPart

internal fun isAbsoluteLocalMediaPath(value: String): Boolean = value.startsWith('/') ||
    value.startsWith("\\\\") || (value.length >= 3 && value[0].isLetter() && value[1] == ':' && value[2] in "/\\")

internal fun localMediaFileUri(path: String): String {
    require(isAbsoluteLocalMediaPath(path))
    val normalized = if (path.startsWith('/')) path else path.replace('\\', '/')
    val encoded = buildString {
        for (byte in normalized.encodeToByteArray()) {
            val value = byte.toInt() and 255
            val char = value.toChar()
            if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~/:") append(char)
            else { append('%'); append("0123456789ABCDEF"[value ushr 4]); append("0123456789ABCDEF"[value and 15]) }
        }
    }
    return when {
        normalized.startsWith("//") -> "file:$encoded"
        normalized.startsWith('/') -> "file://$encoded"
        else -> "file:///$encoded"
    }
}

internal fun localMediaSavePath(url: String): String {
    if (url.startsWith("file:/", true) && !url.startsWith("file://", true)) {
        return localMediaSavePath("file://" + url.substring(5))
    }
    if (!url.startsWith("file://", true)) return url
    val address = url.substring(7)
    val slash = address.indexOf('/')
    val authority = if (slash >= 0) address.substring(0, slash) else address
    val path = if (slash >= 0) address.substring(slash).decodeURLPart() else ""
    if (authority.isNotEmpty() && !authority.equals("localhost", true)) return "//$authority$path"
    return if (path.length >= 4 && path[0] == '/' && path[1].isLetter() && path[2] == ':' && path[3] == '/') path.drop(1) else path
}
