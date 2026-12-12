package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.network.BoardUrlResolver

internal fun normalizeBoardUrlForOfflineLookup(value: String?): String? {
    val candidate = value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val normalizedBase = runCatching {
        BoardUrlResolver.resolveBoardBaseUrl(candidate)
    }.getOrElse {
        candidate
    }
    return normalizedBase
        .substringBefore('?')
        .trimEnd('/')
        .lowercase()
}
