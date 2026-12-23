package com.valoser.futacha.shared.ai

private const val FUTACHA_AI_DEEP_LINK_MAX_CHARS = 64 * 1024
private const val FUTACHA_AI_QUERY_MAX_PAIRS = 64

fun parseFutachaAiDeepLink(raw: String, source: String = "deep-link"): FutachaAiCommand? {
    if (raw.length > FUTACHA_AI_DEEP_LINK_MAX_CHARS) return null
    val value = raw.trim()
    if (value.isEmpty()) return null

    val withoutFragment = value.substringBefore('#')
    val query = withoutFragment.substringAfter('?', missingDelimiterValue = "")
    val pathPart = withoutFragment.substringBefore('?')
    if (!pathPart.hasValidFutachaAiScheme()) return null
    val pathSegments = pathPart
        .replace("://", "/")
        .split('/')
        .mapNotNull { it.trim().takeIf(String::isNotEmpty) }

    val params = parseFutachaAiQuery(query)?.toMutableMap() ?: return null
    val actionId = params.removeAiActionValue()
        ?: pathSegments.lastOrNull()?.takeIf { segment ->
            segment != "futacha" && segment != "ai"
        }?.let(::decodeAiQueryValue)
    val action = FutachaAiAction.fromId(actionId) ?: return null
    // Every pair is kept whole or the link is refused: a value over the limit, a pair past the count, a NUL.
    val accepted = acceptFutachaAiCommandParameters(params) as? FutachaAiParameters.Accepted ?: return null
    return FutachaAiCommand(
        action = action,
        parameters = accepted.parameters,
        source = source
    )
}

/**
 * The link of [action] with every one of [parameters], or null when they are refused or the link would pass its size
 * limit: a link that leaves a parameter out is never made (the pairs that did not fit were dropped, and the link ran
 * without them, its text and the boards after it gone).
 */
fun buildFutachaAiDeepLink(
    action: FutachaAiAction,
    parameters: Map<String, String> = emptyMap()
): String? {
    val accepted = acceptFutachaAiCommandParameters(parameters) as? FutachaAiParameters.Accepted ?: return null
    val link = buildString {
        append("futacha://ai?action=")
        append(encodeAiQueryValue(action.id))
        for ((key, value) in accepted.parameters) {
            append('&').append(encodeAiQueryValue(key)).append('=').append(encodeAiQueryValue(value))
            if (length > FUTACHA_AI_DEEP_LINK_MAX_CHARS) return null
        }
    }
    return link
}

private fun String.hasValidFutachaAiScheme(): Boolean {
    if (!contains("://")) return true
    val scheme = substringBefore("://").trim().lowercase()
    val host = substringAfter("://")
        .substringBefore('/')
        .trim()
        .lowercase()
    return scheme == "futacha" && host == "ai"
}

/**
 * The query's pairs, or null when the link cannot be read whole: more than [FUTACHA_AI_QUERY_MAX_PAIRS] pairs, or one
 * name twice (also written another way: commandId and command_id), or a piece that is no pair ("text=a&b" with its "&"
 * not escaped: "b" was dropped and the text ran cut). The whole link is refused, never a part taken: the
 * first pairs alone dropped a commandId after them, so a link delivered twice ran twice, and of a name given twice the
 * last silently won. The link's size is limited before (FUTACHA_AI_DEEP_LINK_MAX_CHARS), so every pair is looked at.
 */
private fun parseFutachaAiQuery(query: String): Map<String, String>? {
    if (query.isBlank()) return emptyMap()
    val pairs = query.split('&', ';').filter { it.isNotBlank() }.map { pair ->
        val rawKey = pair.substringBefore('=', missingDelimiterValue = "").trim()
        if (rawKey.isEmpty()) return null
        val rawValue = pair.substringAfter('=', missingDelimiterValue = "")
        decodeAiQueryValue(rawKey) to decodeAiQueryValue(rawValue)
    }
    if (pairs.size > FUTACHA_AI_QUERY_MAX_PAIRS) return null
    if (pairs.map { (key, _) -> key.normalizedAiQueryKey() }.toSet().size != pairs.size) return null
    return pairs.toMap()
}

internal fun decodeAiQueryValue(value: String): String {
    // Scan UTF-8 bytes directly. This avoids one boxed Byte object per input
    // byte and keeps the output allocation no larger than the encoded input.
    val input = value.encodeToByteArray()
    val output = ByteArray(input.size)
    var readIndex = 0
    var writeIndex = 0
    while (readIndex < input.size) {
        val current = input[readIndex].toInt() and 0xFF
        when {
            current == '+'.code -> {
                output[writeIndex++] = ' '.code.toByte()
                readIndex += 1
            }
            current == '%'.code && readIndex + 2 < input.size -> {
                val high = input[readIndex + 1].hexDigitValue()
                val low = input[readIndex + 2].hexDigitValue()
                if (high >= 0 && low >= 0) {
                    output[writeIndex++] = ((high shl 4) or low).toByte()
                    readIndex += 3
                } else {
                    output[writeIndex++] = input[readIndex++]
                }
            }
            else -> output[writeIndex++] = input[readIndex++]
        }
    }
    return output.copyOf(writeIndex).decodeToString()
}

private fun Byte.hexDigitValue(): Int = when (val value = toInt() and 0xFF) {
    in '0'.code..'9'.code -> value - '0'.code
    in 'a'.code..'f'.code -> value - 'a'.code + 10
    in 'A'.code..'F'.code -> value - 'A'.code + 10
    else -> -1
}

private fun MutableMap<String, String>.removeAiActionValue(): String? {
    val key = keys.firstOrNull { it.normalizedAiQueryKey() == "action" }
        ?: keys.firstOrNull { it.normalizedAiQueryKey() == "command" }
        ?: return null
    return remove(key)
}

private fun String.normalizedAiQueryKey(): String {
    return trim()
        .lowercase()
        .filter { it != '_' && it != '-' }
}

private fun encodeAiQueryValue(value: String): String {
    val unreserved = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~"
    return buildString {
        value.encodeToByteArray().forEach { byte ->
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            when {
                char in unreserved -> append(char)
                char == ' ' -> append('+')
                else -> append('%').append(code.toString(16).uppercase().padStart(2, '0'))
            }
        }
    }
}
