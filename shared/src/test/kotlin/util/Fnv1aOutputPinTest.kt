package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.state.shareddata.SharedDataMigrations
import com.valoser.futacha.shared.site.stableCompatHash
import com.valoser.futacha.shared.repository.historyArchiveSegmentHash
import com.valoser.futacha.shared.repository.shortStableHash
import com.valoser.futacha.shared.state.fnv1a64Hex
import com.valoser.futacha.shared.state.classicstore.classicPostAttachmentPayloadHash
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 14 stage 4 (11-S6): the seven FNV-1a 64 hashes, pinned before they share one function. Their values are kept
 * on the device (tab keys, file names, image-hash keys, migration marks), so they must not change. Two kinds: over the
 * UTF-8 bytes (the standard), and over the UTF-16 code units. The second kind starts from 1469598103934665603, the
 * standard offset basis (14695981039346656037) with its last digit lost; what it stored depends on that, so it stays.
 * The expected values come from Python, not from the code.
 */
class Fnv1aOutputPinTest {
    private data class Case(val text: String, val utf8: String, val utf16: String)

    private val cases = listOf(
        Case("", "cbf29ce484222325", "14650fb0739d0383"),
        Case("a", "af63dc4c8601ec8c", "44bd8ad473cd9906"),
        Case("https://may.2chan.net/b/res/1001.htm", "519f79ba99a8eae8", "145d5080ec391932"),
        Case("日本語スレ", "3f532fb804df8251", "37bab96ea38f10f9"),
        Case("😀絵文字", "b13617d891f3f10b", "37992a09098d167f"),
        Case("x".repeat(300), "e78ddf9f1ba85555", "a55e5318db0cf2d3"),
    )

    @Test fun overUtf8Bytes() = cases.forEach { (text, utf8, _) ->
        assertEquals(utf8, stableCompatHash(text), text)
        assertEquals(utf8, fnv1a64Hex(text), text)
        assertEquals(utf8, classicPostAttachmentPayloadHash(text.encodeToByteArray()), text)
        assertEquals("fnv1a64:${text.encodeToByteArray().size}:$utf8", SharedDataMigrations.legacyHash(text), text)
    }

    @Test fun overUtf16CodeUnits() = cases.forEach { (text, _, utf16) ->
        assertEquals(utf16, historyArchiveSegmentHash(text), text)
        assertEquals("compat.imagePhash.$utf16", classicImagePhashCachePreferenceKey(" $text "), text)
        assertEquals(utf16.takeLast(8), shortStableHash(text), text)
    }
}
