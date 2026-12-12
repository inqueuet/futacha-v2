package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey

/**
 * Audit 2026-12-08 S04-04: the board alias table only grew; past the preference's 20,000 characters (about 350-500
 * boards ever registered) it threw, and every board pass rolled back from then on.
 */
class CompatBoardAliasesLimitTest {
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private fun board(i: Int) = BoardSummary("board-id-$i", "板$i", "", "https://may.2chan.net/b$i/", "")
    private fun decode(raw: String) = Json.decodeFromString(serializer, raw)

    @Test fun oldBoardsAliasesGoFirstAndTheCurrentOnesStay() {
        var raw: String? = null
        // 600 boards registered once, a batch at a time.
        (0 until 600).chunked(50).forEach { chunk -> raw = updatedCompatBoardAliases(raw, chunk.map(::board)) }
        val current = (550 until 600).map(::board)
        val updated = updatedCompatBoardAliases(raw, current)
        assertTrue(updated.length <= MAX_COMPAT_PREFERENCE_VALUE_CHARS)
        val aliases = decode(updated)
        assertTrue(current.all { it.id in aliases }, "the current boards keep theirs")
    }

    @Test fun aCurrentListTooLargeKeepsTheNewestThatFit() {
        val all = (0 until 600).map(::board)
        val updated = updatedCompatBoardAliases(null, all)
        assertTrue(updated.length <= MAX_COMPAT_PREFERENCE_VALUE_CHARS)
        val aliases = decode(updated)
        assertEquals("board-id-599", aliases.keys.last())
        assertTrue("board-id-0" !in aliases)
    }

    @Test fun aSmallTableIsAsBefore() {
        val updated = updatedCompatBoardAliases(null, listOf(board(1)))
        assertEquals(mapOf("board-id-1" to compatBoardKey(canonicalizeBoardUrl("https://may.2chan.net/b1/")!!)), decode(updated))
    }
}
