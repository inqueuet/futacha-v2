package com.valoser.futacha.shared.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The shared cut (TextCut.kt): never splits a character, never longer than asked, the same as `take` where it does not split. */
class TextCutTest {
    @Test fun aTextThatFitsIsKept() {
        assertEquals("abc", "abc".cutText(3))
        assertEquals("abc", "abc".cutText(10))
        assertEquals("", "abc".cutText(0))
        assertEquals("", "abc".cutText(-1))
        assertEquals("ab", "abc".cutText(2))
    }

    @Test fun aCharacterThatWouldBeSplitIsLeftOut() {
        assertEquals("ねこ", "ねこ🐱だ".cutText(3)) // a surrogate pair
        assertEquals("ねこ🐱", "ねこ🐱だ".cutText(4))
        assertEquals("ab", "ab👍🏽c".cutText(4)) // skin tone: 👍 alone would change the character
        assertEquals("", "👨‍👩‍👧x".cutText(5)) // a ZWJ family is one character
        assertEquals("🇯🇵", "🇯🇵🇺🇸".cutText(5)) // flags pair up
        assertEquals("か゚", "か゚き".cutText(2)) // a combining mark stays with its letter
        assertEquals("", "か゚き".cutText(1))
        assertEquals("a", "a\r\nb".cutText(2)) // CR LF
    }

    @Test fun theMarkedCutFitsWithItsMark() {
        assertEquals("abc", "abc".cutTextMarked(3))
        assertEquals("ab…", "abcd".cutTextMarked(3))
        assertEquals("ね…", "ね🐱だ".cutTextMarked(3))
        assertEquals("ab...", "abcdef".cutTextMarked(5, "..."))
    }

    @Test fun theEndCutStartsAtACharacter() {
        assertEquals("cd", "abcd".cutTextEnd(2))
        assertEquals("だ", "ねこ🐱だ".cutTextEnd(2)) // the low half of 🐱 alone is left out
        assertEquals("🐱だ", "ねこ🐱だ".cutTextEnd(3))
        assertEquals("abcd", "abcd".cutTextEnd(9))
        assertEquals("", "abcd".cutTextEnd(0))
    }

    /** Random texts of hard characters: every cut is a prefix at a character's end, within the length, `take` where safe. */
    @Test fun everyCutOfRandomTextsKeepsItsPromise() {
        val pieces = listOf("a", "あ", "🐱", "👍🏽", "👨‍👩‍👧", "🇯🇵", "か゚", "❤️", "1️⃣", "\r\n", "🏴󠁧󠁢󠁳󠁣󠁴󠁿", "é")
        val random = Random(20261215)
        repeat(2_000) {
            val parts = List(random.nextInt(0, 12)) { pieces[random.nextInt(pieces.size)] }
            val text = parts.joinToString("")
            val ends = parts.runningFold(0) { at, piece -> at + piece.length }.toSet()
            for (max in 0..text.length + 1) {
                val cut = text.cutText(max)
                assertTrue(text.startsWith(cut))
                assertTrue(cut.length <= maxOf(max, 0))
                assertTrue("$text at $max: $cut", cut.length in ends)
                // As long as `take` where `take` ends at a character: the frozen modes look the same then.
                if (max in ends) assertEquals(text.take(max), cut)
                val marked = text.cutTextMarked(max)
                assertTrue(marked.length <= maxOf(max, 1) || marked == text)
                val tail = text.cutTextEnd(max)
                assertTrue(text.endsWith(tail))
                assertTrue(tail.length <= maxOf(max, 0))
                assertTrue("$text tail at $max: $tail", (text.length - tail.length) in ends)
            }
        }
    }

    /** An edit past the limit is refused whole, at the limit and below it is taken; a search word is cut instead. */
    @Test fun anOverLongFieldEditIsRefusedWholeAndOnlyASearchWordIsCut() {
        for (max in listOf(0, 1, 3, 256)) {
            val previous = "p".repeat(minOf(max, 2))
            for (size in listOf(max - 1, max, max + 1, 2 * max + 1).filter { it >= 0 }) {
                val edited = "e".repeat(size)
                assertEquals("$size into $max", if (size <= max) edited else previous, fieldEdit(previous, edited, max))
            }
        }
        // Never a part of what was typed, at a character's edge or not.
        assertEquals("ab", fieldEdit("ab", "ab😀", 3))
        // A text kept whole past the limit can be made shorter, never longer.
        assertEquals("pppp", fieldEdit("ppppp", "pppp", 3))
        assertEquals("ppppp", fieldEdit("ppppp", "pppppp", 3))
        assertEquals("ab😀", searchWordEdit("ab😀c", 4))
        assertEquals("ab", searchWordEdit("ab😀", 3))
    }

    /** A marked cut is never longer than its limit, whatever the mark: none, shorter, as long as, or longer than it. */
    @Test fun aMarkedCutNeverPassesItsLimit() {
        val text = "あいうえお😀かきくけこ"
        for (mark in listOf("", "…", "...", "😀", "👩‍💻")) {
            for (max in 0..text.length + 1) {
                val marked = text.cutTextMarked(max, mark)
                assertTrue("$mark at $max: $marked", marked.length <= max || marked == text)
                if (marked != text && mark.length <= max) assertTrue("$mark at $max: $marked", marked.endsWith(mark))
            }
        }
        assertEquals("", "abc".cutTextMarked(0, "..."))
        assertEquals("a", "abc".cutTextMarked(1, "..."))
        assertEquals("a", "a😀".cutTextMarked(1, "😀"))
    }
}
