package com.valoser.futacha.shared.ai

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every way a command's parameters come in gets the same limit inputs, and each either keeps all of them whole or
 * refuses the whole command. Each entrance cut, cleaned or dropped on its own: a 12,001-character text became 12,000, a
 * link's 33rd pair (the text) was dropped, `A%00B` became `AB` (also in an id, which then matched another command), a
 * built link dropped the pairs that did not fit. The table holds every entrance; a new one fails the structural test.
 */
class FutachaAiParameterEntranceSweepTest {
    /** One entrance: what it made of [parameters], or null when it refused them. */
    private class Entrance(val name: String, val take: (Map<String, String>) -> Map<String, String>?)

    private val entrances = listOf(
        Entrance("a deep link") { parameters ->
            parseFutachaAiDeepLink("futacha://ai?action=draft_reply" + parameters.entries.joinToString("") { (k, v) ->
                "&" + java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
            })?.parameters
        },
        Entrance("a built link") { parameters ->
            buildFutachaAiDeepLink(FutachaAiAction.DraftReply, parameters)?.let { parseFutachaAiDeepLink(it)?.parameters }
        },
        Entrance("the bridge") { parameters ->
            FutachaAiCommandBridge.drainBufferedCommandsForTest()
            val queued = FutachaAiCommandBridge.enqueue(FutachaAiCommand(FutachaAiAction.DraftReply, parameters, "test"))
            val taken = FutachaAiCommandBridge.pollForTest()
            FutachaAiCommandBridge.drainBufferedCommandsForTest()
            if (queued) assertNotNull(taken).parameters else null
        },
        Entrance("App Functions (the same gate, as the service calls it)") { parameters ->
            (acceptFutachaAiCommandParameters(parameters) as? FutachaAiParameters.Accepted)?.parameters
        },
    )

    private val limitInputs: List<Pair<String, Map<String, String>>> = listOf(
        "a text of 12,000" to mapOf("comment" to "あ".repeat(4_000)),
        "a text of 12,001" to mapOf("comment" to "x".repeat(12_001)),
        "12,000 then an emoji" to mapOf("comment" to "x".repeat(11_999) + "😀"),
        "spaces past the limit, then a value" to mapOf("commandId" to " ".repeat(12_001) + "id-1"),
        "32 pairs" to (1..32).associate { "p$it" to "v" },
        "33 pairs, the text last" to (1..32).associate { "p$it" to "v" } + ("comment" to "本文"),
        "a NUL in the text" to mapOf("comment" to "A\u0000B"),
        "a NUL in the id" to mapOf("commandId" to "A\u0000B"),
        "two ids" to mapOf("commandId" to "a", "command_id" to "b"),
        "a name of 65" to mapOf("k".repeat(65) to "v"),
    )

    @Test fun everyEntranceKeepsTheParametersWholeOrRefusesThemAll() {
        var checked = 0
        for (entrance in entrances) for ((case, given) in limitInputs) {
            val made = runCatching { entrance.take(given) }.getOrElse { fail("${entrance.name}, $case threw: $it") }
            if (made == null) { checked++; continue }
            val expected = given.mapKeys { it.key.trim() }.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
            assertEquals(expected, made, "${entrance.name}, $case: kept, so kept whole")
            assertTrue(futachaAiCommandParameterRefusal(given) == null, "${entrance.name}, $case: kept what the gate refuses")
            checked++
        }
        assertEquals(entrances.size * limitInputs.size, checked)
    }

    /** Within the limits every entrance keeps everything; past any of them every entrance refuses. */
    @Test fun theEntrancesAgree() {
        for ((case, given) in limitInputs) {
            val answers = entrances.map { it.name to (it.take(given) != null) }
            val built = answers.first { it.first == "a built link" }
            // A link has a size limit of its own: a link that cannot hold them is refused even when the gate takes them.
            val others = answers - built
            assertEquals(1, others.map { it.second }.distinct().size, "$case: $others")
            if (!others.first().second) assertTrue(!built.second, "$case: a built link took what the others refuse")
        }
    }

    /** 8,000 Japanese characters are within a value's limit, but not within a link's once encoded: no link, not a cut one. */
    @Test fun aLinkThatCannotHoldItsTextIsNotMade() {
        assertNull(buildFutachaAiDeepLink(FutachaAiAction.DraftReply, mapOf("comment" to "あ".repeat(8_000), "board" to "b")))
    }

    /** Every reading of command parameters goes through the gate; the old cutting step is gone. */
    @Test fun everyEntranceIsInTheTableAndNothingCutsParameters() {
        val roots = listOf("../core-wearable/src/main/kotlin", "src/main/kotlin", "../app-android/src/main/java", "../app-wear/src/main/java")
        val sources = roots.flatMap { root -> File(root).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        val readers = sources.filter { file ->
            val text = file.readText()
            "parseFutachaAiQuery(" in text || "enqueueBounded(" in text || "toStringParameters()" in text ||
                Regex("""fun buildFutachaAiDeepLink\(""").containsMatchIn(text)
        }.map { it.name }.toSet()
        assertEquals(setOf("FutachaAiDeepLink.kt", "FutachaAiCommandBridge.kt", "FutachaAppFunctionService.kt"), readers)
        for (file in sources.filter { it.name in readers }) {
            val text = file.readText()
            assertTrue("acceptFutachaAiCommandParameters(" in text, "${file.name} reads parameters without the gate")
            assertTrue("sanitizeFutachaAiCommandParameters" !in text, file.name)
        }
        val service = sources.single { it.name == "FutachaAppFunctionService.kt" }.readText()
        assertTrue(".cutText(" !in service, "App Functions cut a value before it was checked")
        assertTrue(sources.none { "fun sanitizeFutachaAiCommandParameters" in it.readText() })
    }
}
