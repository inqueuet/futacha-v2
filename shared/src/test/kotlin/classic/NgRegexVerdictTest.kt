package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.classic.ftutter.NgRegexVerdict
import com.valoser.futacha.shared.ui.ftutter.FtutterNgMatcher
import com.valoser.futacha.shared.ui.ftutter.FtutterNgRule
import com.valoser.futacha.shared.ui.ftutter.FtutterNgType
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * An NG regular expression answers found, not there, or undetermined, and a found or not-there answer is what the whole
 * text would say. A long post was matched on its first 4,096 characters, and the cut was taken for the post's end: `…$`
 * hid a post that went on. A rule that ran out of its time answered "not there".
 */
class NgRegexVerdictTest {
    private val cut = CLASSIC_NG_REGEX_MAX_TEXT_CHARS

    private val patterns = listOf("合言葉", "あ$", "^x", "続き", "a+b", "あ(?=続)", "end$", "[^a]", "x.{0,3}y", "\\bend\\b")

    /** Texts around the cut: a word at the start, just before it, across it, after it, and a text ending at it. */
    private val texts: List<Pair<String, String>> = listOf(
        "short, no word" to "aaaa",
        "short, a word" to "合言葉です",
        "long, a word at the start" to "合言葉" + "a".repeat(cut + 100),
        "long, the word just before the cut" to "a".repeat(cut - 3) + "合言葉" + "a".repeat(100),
        "long, the word across the cut" to "a".repeat(cut - 1) + "合言葉" + "a".repeat(100),
        "long, the word after the cut" to "a".repeat(cut + 10) + "合言葉",
        "long, あ at the cut and more after" to "a".repeat(cut - 1) + "あ続き",
        "long, end at the cut and more after" to "a".repeat(cut - 3) + "end and more",
        "long, x then y across the cut" to "a".repeat(cut - 2) + "x12y",
        "long, nothing" to "a".repeat(cut + 500),
    )

    /** Every determined answer is the whole text's answer; the sweep counts both kinds so neither is zero. */
    @Test fun aFoundOrNotThereAnswerIsTheWholeTexts() {
        var determined = 0
        var undetermined = 0
        for (pattern in patterns) {
            val word = classicNgRegexWordOrNull(pattern) ?: error("unreadable $pattern")
            val whole = Regex(pattern)
            for ((name, text) in texts) {
                when (val verdict = word.verdict(text)) {
                    NgRegexVerdict.Match -> { determined++; assertTrue(whole.containsMatchIn(text), "$pattern / $name: found, but not in the whole") }
                    NgRegexVerdict.NoMatch -> { determined++; assertFalse(whole.containsMatchIn(text), "$pattern / $name: not there, but in the whole") }
                    NgRegexVerdict.Undetermined -> { undetermined++; assertEquals(verdict.toString(), "Undetermined"); assertTrue(text.length > cut, "$pattern / $name: undetermined on a short text") }
                }
                assertEquals(word.verdict(text) == NgRegexVerdict.Match, word.takes(text), "$pattern / $name")
            }
        }
        assertTrue(determined > 0 && undetermined > 0, "determined=$determined undetermined=$undetermined")
    }

    @Test fun theCutIsNotTakenForThePostsEnd() {
        val anchored = classicNgRegexWordOrNull("あ$")!!
        val post = "a".repeat(cut - 1) + "あ続き"
        assertEquals(NgRegexVerdict.Undetermined, anchored.verdict(post))
        assertFalse(anchored.takes(post), "a post that goes on is not hidden by `あ$`")
        assertEquals(null, anchored.find(post))
    }

    @Test fun aWordFoundBeforeTheCutStillHidesALongPost() {
        val word = classicNgRegexWordOrNull("合言葉")!!
        assertEquals(NgRegexVerdict.Match, word.verdict("合言葉" + "a".repeat(cut + 100)))
        assertEquals("合言葉", word.find("合言葉" + "a".repeat(cut + 100)))
        assertEquals(NgRegexVerdict.Undetermined, word.verdict("a".repeat(cut + 10) + "合言葉"))
    }

    /** ふたったー風: a rule out of its time answers undetermined (it answered "not there"), and is named as not used. */
    @Test fun aRuleOutOfItsTimeIsUndeterminedAndNamed() {
        val rule = FtutterNgRule("合言葉.", FtutterNgType.WORD.stored, isReg = true)
        val spent = FtutterNgMatcher(listOf(rule), null, ruleBudget = Duration.ZERO)
        assertEquals(listOf(NgRegexVerdict.Undetermined), spent.verdicts(FtutterNgType.WORD, "合言葉です"))
        assertTrue(rule in spent.slowRules)
        val fresh = FtutterNgMatcher(listOf(FtutterNgRule("別の語.", FtutterNgType.WORD.stored, isReg = true)), null)
        assertEquals(listOf(NgRegexVerdict.Match), fresh.verdicts(FtutterNgType.WORD, "別の語です"))
        assertEquals(listOf(NgRegexVerdict.NoMatch), fresh.verdicts(FtutterNgType.WORD, "何も無い"))
    }

    /** The matchers answer with the verdict; a caught failure never answers "not there" (`false`) again. */
    @Test fun noMatcherFoldsAFailureIntoNotThere() {
        for (path in listOf("src/main/kotlin/classic/ClassicNgRegex.kt", "src/main/kotlin/ui/ftutter/FtutterNgSupport.kt")) {
            val text = File(path).readText()
            // The matching code's catches: the ones that set the rule aside as slow.
            val catches = Regex("""catch \(_: Throwable\) \{[^}]*\}""").findAll(text).map { it.value }
                .filter { "MarkSlowNgPattern" in it }.toList()
            assertTrue(catches.isNotEmpty(), path)
            for (block in catches) assertTrue("undetermined" in block.lowercase(), "$path: $block")
            assertFalse(Regex("""fun matches\(text: String\): Boolean""").containsMatchIn(text), path)
        }
    }
}
