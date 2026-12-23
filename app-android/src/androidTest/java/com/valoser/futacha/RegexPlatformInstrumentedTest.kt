package com.valoser.futacha

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valoser.futacha.shared.text.REGEX_ANY
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.text.REGEX_WORD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The regular expressions of the app use classes that mean the same on the device as on the JVM the unit tests run on.
 * The shorthand classes do not: on the device (ICU) `\s`, `\d` and `\w` are Unicode classes and `\b` uses them, on the
 * JVM they are ASCII. The code was written for the device's meaning of `\s`, `\d` and `\w`, so each became the characters
 * spelled out (`RegexClasses.kt`; Android 8 and 9 cannot read the Unicode properties' names); checked here on every character of the basic plane against the device's own shorthand.
 * `\b` became an ASCII word edge, the meaning the code was written and tested for: on the device a URL right after a
 * kanji was not found (not hidden in the stored log, read aloud letter by letter). The same table runs on the JVM in
 * `PortableRegexClassesTest`.
 */
@RunWith(AndroidJUnit4::class)
class RegexPlatformInstrumentedTest {
    @Test fun eachClassTheAppUsesMatchesWhatTheDevicesShorthandMatched() {
        val pairs = listOf(
            "[$REGEX_SPACE]" to "\\s",
            "[^$REGEX_SPACE]" to "\\S",
            "\\p{Nd}" to "\\d",
            "\\P{Nd}" to "\\D",
            "[$REGEX_WORD]" to "\\w",
        )
        pairs.forEach { (used, shorthand) ->
            val a = Regex(used)
            val b = Regex(shorthand)
            val differing = (0..0xFFFF).filter { a.matches(it.toChar().toString()) != b.matches(it.toChar().toString()) }
            assertEquals("$used against the device's $shorthand", emptyList<Int>(), differing.take(10))
        }
    }

    @Test fun anyCharacterMatchesALineBreakToo() {
        assertTrue(listOf("a", "\n", "\r", "\u0000", "\u3000", "\uD83D\uDE00").all { Regex(REGEX_ANY).matches(it) })
    }

    @Test fun inlineCaseFoldingWithUMatchesTheDevicesDefault() {
        val differing = (0..0xFFFF).filter {
            val c = it.toChar().toString()
            Regex("(?iu)k").matches(c) != Regex("(?i)k").matches(c)
        }
        assertEquals(emptyList<Int>(), differing)
    }

    @Test fun theDevicesWordEdgeIsNotTheOneTheTestsSaw() {
        // Why the edge is spelled out: the device's \b found no edge between a kanji and a Latin letter.
        assertFalse(Regex("\\bhttps://").containsMatchIn("猫https://example.com"))
        assertTrue(Regex("(?<![A-Za-z0-9_])https://").containsMatchIn("猫https://example.com"))
        assertFalse(Regex("(?<![A-Za-z0-9_])ttps://").containsMatchIn("https://example.com"))
    }
}
