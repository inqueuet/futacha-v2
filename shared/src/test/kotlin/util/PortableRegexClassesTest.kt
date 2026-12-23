package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.text.REGEX_WORD
import com.valoser.futacha.shared.network.extractHttpBoardApiPostingWaitSeconds
import com.valoser.futacha.shared.ui.board.thread.stripUrlsForReadAloud
import com.valoser.futacha.shared.ui.toshiaki.filterCompatArchiveSearchItems
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCacheSearchTerms
import com.valoser.futacha.shared.network.ArchiveSearchItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The classes the app's regular expressions use mean on the JVM what the device's shorthand meant (the device side is
 * `RegexPlatformInstrumentedTest`): the Unicode meaning, which the JVM gives its shorthand only with `(?U)`.
 */
class PortableRegexClassesTest {
    @Test fun eachClassMatchesTheUnicodeMeaningOnTheJvmToo() {
        val pairs = listOf(
            "[$REGEX_SPACE]" to "(?U)\\s",
            "[^$REGEX_SPACE]" to "(?U)\\S",
            "\\p{Nd}" to "(?U)\\d",
            "\\P{Nd}" to "(?U)\\D",
            "[$REGEX_WORD]" to "(?U)\\w",
            "(?iu)k" to "(?U)(?i)k",
        )
        pairs.forEach { (used, unicode) ->
            val a = Regex(used)
            val b = Regex(unicode)
            val differing = (0..0xFFFF).filter { a.matches(it.toChar().toString()) != b.matches(it.toChar().toString()) }
            assertEquals(emptyList(), differing.take(10), "$used against $unicode")
        }
    }

    @Test fun theWordEdgeIsTheAsciiOneEverywhere() {
        val before = Regex("(?<![A-Za-z0-9_])a")
        val after = Regex("a(?![A-Za-z0-9_])")
        listOf(" ", "猫", "Ａ", "１", "é", "_", "b", "9", "-", "\u3000").forEach { other ->
            val asciiWord = other.length == 1 && other[0].code < 128 && (other[0].isLetterOrDigit() || other[0] == '_')
            assertEquals(!asciiWord, before.containsMatchIn(other + "a"), "before $other")
            assertEquals(!asciiWord, after.containsMatchIn("a$other"), "after $other")
        }
    }

    /** What the device did not do with its \b: these failed on the device, though the JVM passed them. */
    @Test fun aUrlRightAfterJapaneseTextIsFound() {
        assertEquals("画像はこちらhttps://example.com/…", redactLogUrls("画像はこちらhttps://example.com/secret/path?q=1"))
        assertFalse("https" in stripUrlsForReadAloud("猫https://example.com/a.jpg　犬"))
        assertTrue(stripUrlsForReadAloud("猫https://example.com/a.jpg　犬").endsWith("犬"))
        assertEquals(300L, extractHttpBoardApiPostingWaitSeconds("あと5m後に書き込めます"))
    }

    /** Both searches split on the ideographic space as on a space, on the device and in the tests alike. */
    @Test fun anIdeographicSpaceSplitsSearchWordsAsASpaceDoes() {
        assertEquals(toshiakiCacheSearchTerms("猫 犬").map { it.raw }, toshiakiCacheSearchTerms("猫\u3000犬").map { it.raw })
        assertEquals(listOf("猫", "犬"), toshiakiCacheSearchTerms("猫\u3000犬").map { it.raw })
        val items = listOf(item("1", "猫の話"), item("2", "犬の話"), item("3", "猫と犬"))
        for (mode in listOf("AND", "OR")) {
            assertEquals(
                filterCompatArchiveSearchItems(items, "猫 犬", mode).map { it.threadId },
                filterCompatArchiveSearchItems(items, "猫\u3000犬", mode).map { it.threadId },
                mode
            )
        }
        assertEquals(listOf("3"), filterCompatArchiveSearchItems(items, "猫\u3000犬", "AND").map { it.threadId })
        assertEquals(listOf("1", "2", "3"), filterCompatArchiveSearchItems(items, "猫\u3000犬", "OR").map { it.threadId })
    }

    private fun item(id: String, title: String) =
        ArchiveSearchItem(threadId = id, server = "may", board = "b", title = title, htmlUrl = "https://may.2chan.net/b/res/$id.htm")
}
