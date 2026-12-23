package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A content type a server or another app wrote is read by `MimeType.parseOrNull`; `parse`, which throws at one that is
 * not `type/subtype`, takes only a type written in the app. A picture answered with `Content-Type: jpeg` was left out of
 * a thread's save.
 */
class OutsideTypeArchitectureTest {
    private fun parsedFromOutside(text: String) = Regex("""\bMimeType\.parse\(\s*(?!")""").findAll(text).count()

    @Test fun aTypeFromOutsideNeverThrows() {
        val files = ProductionCode.files.filter { it.nameWithExtension != "MimeType.kt" }
        assertTrue("the types from outside were found", files.sumOf { Regex("""\bMimeType(?:\.|::)parseOrNull\b""").findAll(it.text).count() } >= 4)
        assertEquals("use parseOrNull", emptyMap<String, Int>(), files.byName { parsedFromOutside(it) }.filterValues { it > 0 })
        assertEquals(1, parsedFromOutside("MimeType.parse(header)"))
        assertEquals(0, parsedFromOutside("""MimeType.parse("image/webp")"""))
    }

    /** A device without a WebView now answers null; the part that throws is for work whose failure is told as its own. */
    @Test fun aScreenAsksWhetherTheDeviceCanMakeAWebView() {
        val made = Regex("""\bFutachaWebViews\.create\(""")
        val files = ProductionCode.files.filter { it.nameWithExtension != "FutachaWebViews.kt" }
        assertTrue(files.sumOf { Regex("""\bFutachaWebViews\.createOrNull\(""").findAll(it.text).count() } >= 3)
        assertEquals(emptyList<String>(), files.filter { it.text.contains(made) }.map { it.nameWithExtension })
    }
}
