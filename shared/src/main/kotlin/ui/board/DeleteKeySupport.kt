package com.valoser.futacha.shared.ui.board

internal const val MAX_STORED_DELETE_KEY_LENGTH = 8

/**
 * The delete key to remember after a post, or null when it is longer than a remembered key may be: the key stays as it
 * was. A key is never cut: a cut key is not the one the post was sent with, and it deletes nothing.
 */
internal fun storableDeleteKey(value: String): String? = value.trim().takeIf { it.length <= MAX_STORED_DELETE_KEY_LENGTH }

internal fun normalizeDeleteKeyForSubmit(value: String): String {
    return value.trim()
}

internal fun hasDeleteKeyForSubmit(value: String): Boolean {
    return normalizeDeleteKeyForSubmit(value).isNotBlank()
}

internal fun resolveDeleteKeyAutofill(
    currentValue: String,
    lastUsedDeleteKey: String
): String {
    return if (currentValue.isBlank()) lastUsedDeleteKey else currentValue
}
