package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicBoard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a form says of what it holds is what is stored: a rule's board, and a body typed beside a stored one. */
class ToshiakiStoredWordsShownTest {
    private val board = ClassicBoard("may", "may/b", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0)

    @Test fun aDeletedBoardIsNotToldAsEveryBoard() {
        assertEquals("すべての板", toshiakiWatchBoardLabel(null, listOf(board)))
        assertEquals("may/b", toshiakiWatchBoardLabel("may", listOf(board)))
        assertEquals("削除された板", toshiakiWatchBoardLabel("gone", listOf(board)))
        assertEquals("削除された板", toshiakiWatchBoardLabel("may", emptyList()))
    }

    /** Neither text is lost whatever was typed while the stored one was being read, and joining again adds nothing. */
    @Test fun aBodyTypedBesideAStoredOneLosesNeither() {
        val texts = listOf("", "あ", "保存した本文", "保存した本文\nその続き", "別の本文", " 空白 ")
        for (stored in texts) for (typed in texts) {
            val joined = joinTypedAfterStored(stored, typed)
            assertTrue(typed in joined && stored in joined, "stored=$stored typed=$typed: $joined")
            assertEquals(joined, joinTypedAfterStored(stored, joined), "joined twice")
        }
    }
}
