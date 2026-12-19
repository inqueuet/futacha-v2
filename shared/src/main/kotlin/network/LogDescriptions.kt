package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.network.url.Url

internal fun describeUrlForLog(url: String): String {
    val trimmed = url.trim()
    val scheme = trimmed.substringBefore(':', "")
        .lowercase()
        .takeIf { candidate ->
            candidate.isNotEmpty() && candidate.length <= 32 &&
                candidate.first().isLetter() &&
                candidate.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }
        }
        ?: "unknown"
    val host = if (scheme == "http" || scheme == "https") {
        runCatching { Url(trimmed).host.lowercase().cutText(255) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    } else {
        null
    }
    return buildString {
        append("scheme=")
        append(scheme)
        host?.let {
            append(", host=")
            append(it)
        }
        append(", length=")
        append(url.length)
    }
}

internal fun describeFailureForLog(error: Throwable): String =
    error::class.simpleName
        ?.cutText(96)
        ?.takeIf { it.isNotBlank() }
        ?: "Throwable"
