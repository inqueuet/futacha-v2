package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every address the readers accept gets a key, and a thread's board reads back as that board, and the board's
 * `res/{no}.htm` as that thread. Seeded random paths of the parts that confuse a reader (dot segments, `res`, file names,
 * repeated slashes, escapes) and lengths around the limit.
 */
class KeyableAddressPropertyTest {
    private val limit = 8_192
    private val parts = listOf("b", "res", "1", "2.htm", "3.htm", ".", "..", "%2e", "%2E%2e", ".%2e", "futaba.php", "futaba.htm",
        "", "img", "B", "a-b", "123", "res.htm", "...")

    private fun checkBoard(input: String) {
        val board = canonicalizeBoardUrl(input) ?: return
        assertTrue(board.length <= limit, input)
        compatBoardKey(board)
        assertEquals(board, canonicalizeBoardUrl(board), "a board reads back as itself: $input")
        assertNull(canonicalizeThreadUrl(board), "a board is no thread: $input")
        val thread = canonicalizeThreadUrl("${board}res/5.htm")
        if (thread != null) assertEquals(board, thread.canonicalBoardUrl, "the board's thread is on the board: $input")
        else assertTrue(board.endsWith(".net/") || "${board}res/5.htm".length > limit, "only the top or a too long one has no thread: $input")
    }

    private fun checkThread(input: String) {
        val thread = canonicalizeThreadUrl(input) ?: return
        assertTrue(thread.canonicalUrl.length <= limit, input)
        compatTabKey(thread.canonicalUrl)
        compatBoardKey(thread.canonicalBoardUrl)
        assertEquals(thread, canonicalizeThreadUrl(thread.canonicalUrl), "a thread reads back as itself: $input")
        assertEquals(thread.canonicalBoardUrl, canonicalizeBoardUrl(thread.canonicalBoardUrl), "its board reads back: $input")
        assertEquals(thread, canonicalizeThreadUrl("${thread.canonicalBoardUrl}res/${thread.threadNo}.htm"), "thread → board → thread: $input")
        assertTrue(thread.boardPath.split('/').none { it.lowercase() in setOf("res", "futaba.php", "futaba.htm") || it.replace("%2e", ".", true).all { c -> c == '.' } }, input)
    }

    @Test fun everyAcceptedAddressHasAKeyAndReadsBack() {
        val random = Random(20261218)
        var boards = 0
        var threads = 0
        repeat(20_000) {
            val prefix = (0 until random.nextInt(0, 7)).joinToString("/") { parts.random(random) }
            // Half are thread-shaped, so the threads are tried as often as the boards.
            val path = if (random.nextBoolean()) "$prefix/res/${random.nextInt(0, 1_000)}.htm" + (if (random.nextBoolean()) "/" else "")
            else prefix + if (random.nextBoolean()) "/" else ""
            val scheme = if (random.nextBoolean()) "http" else "https"
            val host = listOf("may.2chan.net", "IMG.2chan.net", "2chan.net").random(random)
            val input = "$scheme://$host/$path"
            checkBoard(input); checkThread(input)
            if (canonicalizeBoardUrl(input) != null) boards++
            if (canonicalizeThreadUrl(input) != null) threads++
        }
        assertTrue(boards > 1_000 && threads > 1_000, "the sweep tried both shapes ($boards boards, $threads threads)")
    }

    @Test fun lengthsAroundTheLimitAreKeyableOrRefused() {
        for (scheme in listOf("http", "https")) for (delta in -12..12) {
            val prefix = "$scheme://may.2chan.net/"
            val boardInput = prefix + "b".repeat(limit - prefix.length + delta)
            checkBoard(boardInput); checkThread(boardInput)
            val threadInput = prefix + "b".repeat(limit - prefix.length - "/res/1.htm".length + delta) + "/res/1.htm"
            checkBoard(threadInput); checkThread(threadInput)
        }
        // The case found: an 8,192-character http board grows to 8,194 as https with a closing slash.
        val found = "http://may.2chan.net/" + "b".repeat(limit - "http://may.2chan.net/".length)
        assertNull(canonicalizeBoardUrl(found))
    }

    @Test fun theShapesThatNamedTwoThingsNameOneOrNone() {
        assertNull(canonicalizeThreadUrl("https://may.2chan.net/b/res/2.htm/res/3.htm"))
        assertNull(canonicalizeBoardUrl("https://may.2chan.net/b/res/2.htm/"))
        assertNull(canonicalizeBoardUrl("https://may.2chan.net/a/../b/"))
        assertNull(canonicalizeBoardUrl("https://may.2chan.net/a/%2e%2e/b/"))
        assertNull(canonicalizeThreadUrl("https://may.2chan.net/./b/res/1.htm"))
        assertEquals("https://may.2chan.net/b/", canonicalizeBoardUrl("http://MAY.2chan.net//b//futaba.php?mode=cat"))
        assertEquals("https://may.2chan.net/b/res/12.htm", canonicalizeThreadUrl("http://may.2chan.net//b/res/12.htm/#r1")?.canonicalUrl)
        assertEquals("https://2chan.net/", canonicalizeBoardUrl("https://2chan.net/futaba.htm"))
        assertNull(canonicalizeBoardUrl("https://img.2chan.net/futaba.htm/futaba.php/"))
        assertNull(canonicalizeThreadUrl("https://img.2chan.net/b/futaba.php/res/1.htm"))
    }

    /** An address an older version doubled names the thread it repeats; any other doubled path names none. */
    @Test fun aDoubledThreadIsTheThreadItRepeats() {
        val thread = canonicalizeThreadUrl("https://may.2chan.net/b/res/123.htm")
        for (doubled in listOf("https://may.2chan.net/b/res/123.htm/res/123.htm", "http://may.2chan.net/b/res/123.htm/res/123.htm/res/123.htm/",
            "https://may.2chan.net/b/RES/123.HTM/res/123.htm")) {
            assertEquals(thread, com.valoser.futacha.shared.site.canonicalizeDoubledThreadUrl(doubled), doubled)
        }
        for (other in listOf("https://may.2chan.net/b/res/2.htm/res/3.htm", "https://may.2chan.net/b/res/123.htm", "https://may.2chan.net/res/1.htm/res/1.htm",
            "https://may.2chan.net/b/res/1.htm/res", "https://may.2chan.net/b/res/1.htm/x/1.htm", "https://may.2chan.net/a/../b/res/1.htm/res/1.htm")) {
            assertNull(com.valoser.futacha.shared.site.canonicalizeDoubledThreadUrl(other), other)
        }
    }

    /** An NG word can be longer than an address; its id never fails (the hash values themselves are pinned in `Fnv1aOutputPinTest`). */
    @Test fun anNgIdOfAnyLength() {
        for (kind in ClassicNgKind.entries) classicNgRuleId(kind, "", "x".repeat(10_000))
    }
}
