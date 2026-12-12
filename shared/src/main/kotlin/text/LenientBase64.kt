package com.valoser.futacha.shared.text

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Decodes Base64 as it is, then with the URL-safe letters turned standard, then with the missing padding added; null
 * when none of them reads (Phase 14 stage 4, 11-S6: the two hand-written copies of these steps). The caller cleans
 * [candidate] first (its own whitespace rules).
 */
@OptIn(ExperimentalEncodingApi::class)
internal fun decodeBase64Lenient(candidate: String): ByteArray? {
    fun decode(text: String): ByteArray? = runCatching { Base64.decode(text) }.getOrNull()
    decode(candidate)?.let { return it }
    val standard = candidate.replace('-', '+').replace('_', '/')
    decode(standard)?.let { return it }
    return decode(standard + "=".repeat((4 - standard.length % 4) % 4))
}
