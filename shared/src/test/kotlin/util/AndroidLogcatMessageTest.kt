package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidLogcatMessageTest {
    private val withUrl = "failed https://may.2chan.net/27/res/123.htm?x=1"

    @Test fun releaseBuildsPrintOnlyWarningsAndErrorsWithAddressesCut() {
        assertNull(androidLogcatMessage("DEBUG", withUrl, debuggable = false))
        assertNull(androidLogcatMessage("INFO", withUrl, debuggable = false))
        assertEquals("failed https://may.2chan.net/…", androidLogcatMessage("WARN", withUrl, debuggable = false))
        assertEquals("failed https://may.2chan.net/…", androidLogcatMessage("ERROR", withUrl, debuggable = false))
    }

    @Test fun debugBuildsPrintEverythingAsIs() {
        assertEquals(withUrl, androidLogcatMessage("DEBUG", withUrl, debuggable = true))
    }

    @Test fun releaseBuildsCutAddressesInsideTheStackTraceToo() {
        val trace = "io.ktor.client.plugins.HttpRequestTimeoutException: Request timeout has expired " +
            "[url=https://may.2chan.net/27/res/123.htm?x=1]\n\tat Foo.bar(Foo.kt:1)"
        assertEquals(
            "boom\nio.ktor.client.plugins.HttpRequestTimeoutException: Request timeout has expired " +
                "[url=https://may.2chan.net/…\n\tat Foo.bar(Foo.kt:1)",
            androidLogcatErrorText("boom", trace, debuggable = false)
        )
        assertEquals("boom\n$trace", androidLogcatErrorText("boom", trace, debuggable = true))
        assertEquals("boom", androidLogcatErrorText("boom", null, debuggable = false))
    }

    @Test fun aLongTraceIsSplitIntoEntriesBelowTheLimitAtLineEnds() {
        val lines = List(300) { "\tat com.example.Frame$it.call(Frame.kt:$it)" }
        val text = (listOf("boom") + lines + "Caused by: root cause").joinToString("\n")
        val entries = androidLogcatEntries(text, maxBytes = 1_000)
        assertTrue(entries.size > 1)
        assertTrue(entries.all { it.encodeToByteArray().size <= 1_000 })
        assertEquals(text, entries.joinToString("\n"))
        assertTrue(entries.last().endsWith("Caused by: root cause"))
        assertEquals(listOf("short"), androidLogcatEntries("short"))
    }

    @Test fun aSingleLineOverTheLimitIsBrokenWithoutSplittingACharacter() {
        val line = "あ".repeat(500) // 1,500 bytes
        val entries = androidLogcatEntries(line, maxBytes = 1_000)
        assertTrue(entries.all { it.encodeToByteArray().size <= 1_000 })
        assertEquals(line, entries.joinToString(""))
    }
}
