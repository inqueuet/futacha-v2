package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.classic.ftutter.FTUTTER_NG_REGEX_STEP_TRIES
import com.valoser.futacha.shared.classic.ftutter.ftutterRegexIsTooSlow
import com.valoser.futacha.shared.classic.ftutter.ngRegexSearchForm
import com.valoser.futacha.shared.classic.ftutter.ngSearchRegexOrNull
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** An ordinary NG expression is not taken for a slow one because the phone was busy, or because it is written `.*word.*`. */
class NgRegexFairTimeTest {
    /** Every [slowEvery]th measurement takes 80 ms, as when the thread is stopped in the middle; the others take none. */
    private class Interrupted(private val slowEvery: Int) : TimeSource {
        private var marks = 0
        override fun markNow(): TimeMark {
            val taken = if (++marks % slowEvery == 0) 80.milliseconds else Duration.ZERO
            return object : TimeMark { override fun elapsedNow() = taken }
        }
    }

    @Test fun oneInterruptedTryDoesNotMakeAPatternSlow() {
        assertFalse(ftutterRegexIsTooSlow(Regex("転載|まとめ"), "転載|まとめ", timeSource = Interrupted(slowEvery = 5)))
        assertTrue(ftutterRegexIsTooSlow(Regex("転載|まとめ"), "転載|まとめ", timeSource = Interrupted(slowEvery = 1)), "slow at every try")
        assertTrue(FTUTTER_NG_REGEX_STEP_TRIES >= 2)
    }

    /** The limits are on the work of the thread, not on the clock: the clock runs on while other apps have the CPU. */
    @Test fun noLimitOnAnNgExpressionReadsTheClock() {
        for (path in listOf("classic/ClassicNgRegex.kt", "classic/ftutter/FtutterNgSupport.kt", "ui/ftutter/FtutterNgSupport.kt")) {
            val code = File("src/main/kotlin/$path").readText()
            assertTrue("ThreadWorkTime" in code, path)
            assertFalse(Regex("""TimeSource\.Monotonic|nanoTime|elapsedRealtime|currentTimeMillis""").containsMatchIn(code), path)
        }
    }

    @Test fun theEndsAreTakenOffOnlyWhereTheAnswerStaysTheSame() {
        val forms = mapOf(
            ".*広告.*" to "広告", ".*.*広告" to "広告", "広告.*" to "広告", ".*" to "", ".*a|b.*" to "a|b", "^.*広告" to "^.*広告",
            ".*+広告" to ".*+広告", ".*?広告" to ".*?広告", """広告\.*""" to """広告\.*""", """広告\\.*""" to """広告\\""",
            """\Q.*広告.*\E""" to """\Q.*広告.*\E""", """.*\G広告""" to """.*\G広告""", "(?x)広告 # .*" to "(?x)広告 # .*", "(.*広告.*)" to "(.*広告.*)",
        )
        forms.forEach { (pattern, form) -> assertEquals(form, ngRegexSearchForm(pattern), pattern) }
    }

    /** Whatever the pattern and the text, the shorter form gives the answer of the written one. */
    @Test fun theShorterFormAnswersAsTheWrittenOne() {
        val random = Random(27)
        val parts = listOf("a", "b", ".", ".*", ".*?", ".*+", "a+", "[ab]", "(a|b)", "|", "^", "$", "\\.", "\\b", "(?=a)", "(?<=b)", "\\n", "b{2}")
        val letters = "ab.\n"
        var shorter = 0
        repeat(20_000) {
            val pattern = (if (random.nextInt(3) == 0) ".*" else "") + (1..random.nextInt(1, 5)).joinToString("") { parts[random.nextInt(parts.size)] } +
                (if (random.nextInt(3) == 0) ".*" else "")
            val written = runCatching { Regex(pattern) }.getOrNull() ?: return@repeat
            val used = ngSearchRegexOrNull(pattern)!!
            if (used.pattern != pattern) shorter++
            repeat(4) {
                val text = (0 until random.nextInt(0, 9)).map { letters[random.nextInt(letters.length)] }.joinToString("")
                assertEquals(written.containsMatchIn(text), used.containsMatchIn(text), "$pattern as ${used.pattern} in ${text.replace("\n", "\\n")}")
            }
        }
        assertTrue(shorter > 2_000, "the sweep shortened $shorter patterns")
    }

    @Test fun whatWasFoundIsStillTheWholeOfTheWrittenPattern() {
        val word = classicNgRegexWordOrNull(".*広告.*")!!
        assertEquals("これは広告です", word.find("前の行\nこれは広告です\n次の行"))
        assertEquals(null, word.find("何も無い"))
        assertTrue(word.takes("これは広告です"))
    }

    @Test fun aRuleThatIsNotUsedSaysWhy() {
        fun rule(word: String, regex: Boolean) = ClassicNgRule(classicNgRuleId(ClassicNgKind.THREAD_IGNORE, "*", word), ClassicNgKind.THREAD_IGNORE, "*", word, 0, isRegex = regex)
        assertEquals(null, classicNgRuleProblem(rule(".*広告.*", true)))
        assertEquals(null, classicNgRuleProblem(rule("(q+){1,30}r", false)), "a plain word is never tried")
        assertEquals(CLASSIC_NG_REGEX_UNREADABLE_PROBLEM, classicNgRuleProblem(rule("[", true)))
        assertEquals(CLASSIC_NG_REGEX_SLOW_PROBLEM, classicNgRuleProblem(rule("(k+){1,30}m", true)))
    }
}
