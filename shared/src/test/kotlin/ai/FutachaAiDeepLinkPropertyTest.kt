package com.valoser.futacha.shared.ai

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.stringPattern
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Whatever a link holds, its command id is never lost: the link is refused whole, or the command carries the id it was
 * given, under any way of writing its name and at any place among any number of pairs. Inputs come from a fixed seed.
 */
class FutachaAiDeepLinkPropertyTest {
    private val config = PropTestConfig(seed = 20261215L, iterations = 2_000)
    private val idNames = listOf("commandId", "command_id", "CommandId", "command-id", "COMMANDID")

    @Test fun aGivenIdIsKeptOrTheWholeLinkRefused() = runBlocking<Unit> {
        checkAll(
            config,
            Arb.int(0..90),
            Arb.int(0..90),
            Arb.element(idNames),
            Arb.stringPattern("[A-Za-z0-9-]{1,40}"),
        ) { others, at, idName, id ->
            val pairs = (0 until others).map { "p$it=v$it" }.toMutableList()
            pairs.add(at.coerceAtMost(pairs.size), "$idName=$id")
            val command = parseFutachaAiDeepLink("futacha://ai?action=open_board&" + pairs.joinToString("&"))
            // The action is no parameter: past the gate's count the whole link is refused, never cut.
            if (pairs.size + 1 > 64 || pairs.size > FUTACHA_AI_COMMAND_MAX_PARAMETER_COUNT) {
                assertNull(command, "${pairs.size + 1} pairs are refused, not cut")
            } else {
                assertEquals(FutachaAiCommandId.Id(id), command?.id(), "$idName at $at of ${pairs.size + 1}")
            }
        }
    }

    @Test fun aNameGivenTwiceIsRefusedWhicheverWayItIsWritten() = runBlocking<Unit> {
        checkAll(config, Arb.element(idNames), Arb.element(idNames), Arb.list(Arb.stringPattern("[a-z]{1,8}"), 0..10), Arb.int()) {
                first, second, filler, order ->
            val pairs = filler.mapIndexed { i, v -> "f$i=$v" } + listOf("$first=a", "$second=b")
            val link = "futacha://ai?action=open_board&" + pairs.shuffled(kotlin.random.Random(order)).joinToString("&")
            assertNull(parseFutachaAiDeepLink(link), link)
        }
    }

    /** "text=a&b" with its "&" not escaped: the text ran as "a". A piece that is no pair refuses the link, wherever it is. */
    @Test fun aPieceThatIsNoPairRefusesTheLink() = runBlocking<Unit> {
        checkAll(config, Arb.stringPattern("[a-zA-Z0-9]{1,12}"), Arb.element(listOf("&", ";")), Arb.int(0..2)) { piece, separator, at ->
            for (broken in listOf(piece, "=$piece")) {
                val pairs = mutableListOf("action=open_board", "board=b", "query=猫").apply { add(at + 1, broken) }
                val link = "futacha://ai?" + pairs.joinToString(separator)
                assertNull(parseFutachaAiDeepLink(link), link)
            }
        }
        // An empty piece (a separator at the end, two in a row) holds nothing to lose.
        assertEquals(mapOf("board" to "b"), parseFutachaAiDeepLink("futacha://ai?action=open_board&&board=b&")?.parameters)
    }

    @Test fun anIdThatCannotBeRememberedIsUnusableNeverNone() = runBlocking<Unit> {
        checkAll(config, Arb.int(1..400), Arb.element(idNames)) { length, idName ->
            val id = "あ".repeat(length)
            val made = FutachaAiCommand(FutachaAiAction.OpenBoard, mapOf(idName to id))
            val expected = if (id.encodeToByteArray().size <= FUTACHA_AI_COMMAND_ID_MAX_BYTES) FutachaAiCommandId.Id(id)
            else FutachaAiCommandId.Unusable
            assertEquals(expected, made.id())
            assertTrue(made.id() != FutachaAiCommandId.None)
        }
    }
}
