package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.text.normalizeCompatCatalogMatchText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The watch-word patrol converts each word and each title once: a catalog of 3,000 threads against 500 words is 3,500
 * conversions, not one more conversion of the title for every word it matched.
 */
class WatchMatchNormalizeOnceTest {
    private val board = ClassicBoard("b", "板", "https://may.2chan.net/b/", "https://may.2chan.net/b/futaba.php", 1)

    @Test fun eachWordAndEachTitleIsConvertedOnce() {
        val words = (1..500).map { "語$it" }
        // Every title holds every word, so a converter run per matched word would show at once.
        val allWords = words.joinToString(" ")
        val items = (1..3_000).map { CatalogItem("$it", "https://may.2chan.net/b/res/$it.htm", "$allWords スレ$it", null, null, replyCount = 1) }
        var conversions = 0
        val matches = collectCompatWatchMatches(board, items, words, emptyList(), 1L) { conversions++; normalizeCompatCatalogMatchText(it) }
        assertEquals(3_500, conversions)
        assertEquals(3_000, matches.size)
        assertEquals(words, matches.first().words)
    }

    @Test fun theWordsKeptAreTheMatchedOnesAsWritten() {
        val items = listOf(CatalogItem("1", "https://may.2chan.net/b/res/1.htm", "ＮＥＫＯ と いぬ", null, null, replyCount = 1))
        val matches = collectCompatWatchMatches(board, items, listOf("neko", "  ", "ｲﾇ", "とり"), emptyList(), 1L)
        assertEquals(listOf("neko", "ｲﾇ"), matches.single().words)
    }
}
