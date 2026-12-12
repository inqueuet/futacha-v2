package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.classic.ftutter.ftutterIsSlowNgPattern
import com.valoser.futacha.shared.classic.ftutter.ftutterRegexIsSafe
import com.valoser.futacha.shared.classic.ftutter.ftutterRegexIsTooSlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The 2026-11-08 audit's D1/D2: Android cannot stop a running match, and the short probe (256 characters)
 * let a pattern like `a*a*b` through — 15 ms at 256 characters but seconds at 2,000. A long post is now
 * matched only after the pattern was probed up to [CLASSIC_NG_REGEX_MAX_TEXT_CHARS], and only its beginning.
 */
class CompatNgRegexLongTextTest {
    @Test fun aPatternFastOnShortTextsButCubicOnLongOnesIsRefusedBeforeALongPost() {
        val pattern = "k*k*m"
        val regex = Regex(pattern)
        assertTrue(ftutterRegexIsSafe(pattern, regex), "The short probe still lets it through")
        // Like Android: the plain string, so nothing can stop the probe from the inside.
        assertTrue(
            ftutterRegexIsTooSlow(
                regex, pattern,
                input = { probe, _ -> probe },
                lengths = CLASSIC_NG_REGEX_LONG_PROBE_LENGTHS,
                stepLimitFor = ::classicLongProbeStepLimit
            ),
            "The long probe catches it"
        )
        val word = classicNgRegexWordOrNull(pattern)!!
        val started = TimeSource.Monotonic.markNow()
        assertFalse(word.matches("k".repeat(3_000) + "x"))
        assertTrue(started.elapsedNow() < 5.seconds, "Refused instead of matched: ${started.elapsedNow()}")
        assertTrue(ftutterIsSlowNgPattern(pattern), "Shown as not used in the NG list")
    }

    @Test fun anOrdinaryQuadraticPatternStaysUsableOnLongPosts() {
        val word = classicNgRegexWordOrNull("q+r")!!
        assertTrue(classicRegexIsSafeForLongText(word.pattern, word.regex))
        assertTrue(word.matches("q".repeat(3_000) + "r"))
        assertFalse(ftutterIsSlowNgPattern("q+r"))
    }

    @Test fun onlyTheBeginningOfAVeryLongPostIsMatched() {
        val word = classicNgRegexWordOrNull("合言葉[0-9]")!!
        assertTrue(word.matches("あ".repeat(100) + "合言葉1"))
        assertFalse(word.matches("あ".repeat(CLASSIC_NG_REGEX_MAX_TEXT_CHARS) + "合言葉1"))
    }

    @Test fun aPatternIsCompiledOnceAndFindNamesThePartItFound() {
        assertSame(classicNgRegexWordOrNull("ウマ娘|競馬"), classicNgRegexWordOrNull("ウマ娘|競馬"))
        assertNull(classicNgRegexWordOrNull("(壊れた"))
        assertEquals("競馬", classicNgRegexWordOrNull("ウマ娘|競馬")!!.find("今日の競馬"))
        assertNull(classicNgRegexWordOrNull("ウマ娘|競馬")!!.find("今日の天気"))
    }

    @Test fun theLongProbeAllowsQuadraticGrowthUpToOneMatchsLimit() {
        assertEquals(listOf(512, 1024, 2048, 4096), CLASSIC_NG_REGEX_LONG_PROBE_LENGTHS)
        assertEquals(100, classicLongProbeStepLimit(512).inWholeMilliseconds)
        assertEquals(200, classicLongProbeStepLimit(4096).inWholeMilliseconds)
    }
}
