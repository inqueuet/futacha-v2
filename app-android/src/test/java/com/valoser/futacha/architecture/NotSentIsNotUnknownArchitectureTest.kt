package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A request refused before it left the phone (`RequestNotSentException`: an ambiguous address, one OkHttp cannot build)
 * reached no server, so its result is known: it failed. Where a caught failure of an outward write is turned into a
 * result not known (Futaba's `PostResultUnknownException`, あいもげ's `AimogeNoAnswerException.Lost`), the same catch first
 * sets the refused one apart. あいもげ's sends told a refused post or action as 「結果を確認できませんでした」.
 */
class NotSentIsNotUnknownArchitectureTest {
    private val catchAll = Regex("""catch\s*\(\s*(?:@\w+(?:\([^)]*\))?\s*)*\w+\s*:\s*(?:Exception|Throwable|java\.io\.IOException|IOException)\s*\)\s*\{""")
    private val unknown = Regex("""\bPostResultUnknownException\s*\(|\bunconfirmedHttpBoardApiPostResult\s*\(|\bAimogeNoAnswerException\.Lost\s*\(""")

    private fun block(code: String, open: Int): String {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) { '{' -> depth++; '}' -> if (--depth == 0) return code.substring(open, i + 1) }
        }
        return code.substring(open)
    }

    /** Catches that need no word of it, by "File.kt:function", each with why. */
    private val known = mapOf(
        "HttpBoardApi.kt:submitPost" to "reads the body of an answer that came: the request was sent",
        "FutaboardApi.kt:judgePost" to "reads the body of an answer that came: the request was sent",
    )

    private val function = Regex("""\bfun\s+(?:[\w.<>?]+\.)?(\w+)\s*\(""")

    /** "File.kt:function" of the catches in [code] that make a result not known with no word of a request not sent. */
    private fun found(name: String, code: String): List<String> = catchAll.findAll(code).mapNotNull { match ->
        val caught = block(code, match.range.last)
        val where = function.findAll(code.substring(0, match.range.first)).lastOrNull()?.groupValues?.get(1)
        "$name:$where".takeIf { unknown.containsMatchIn(caught) && "RequestNotSentException" !in caught }
    }.toList()

    @Test fun aCaughtFailureMadeUnknownSetsTheRefusedOneApart() {
        val all = ProductionCode.files.filter { it.extension == "kt" }
            .flatMap { found(it.nameWithExtension, blankCommentsAndStrings(it.text)) }.filter { it !in known }
        assertEquals("a caught failure told as a result not known, a request never sent too", emptyList<String>(), all)
        // Each known catch is still there (a rename leaves a line that no longer excuses anything).
        val stillThere = ProductionCode.files.filter { it.extension == "kt" }.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            catchAll.findAll(code).mapNotNull { m -> function.findAll(code.substring(0, m.range.first)).lastOrNull()?.groupValues?.get(1)?.let { "${file.nameWithExtension}:$it" } }
        }.toSet()
        assertEquals("known catches that are gone", emptyList<String>(), known.keys.filter { it !in stillThere })
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            suspend fun send(): A {
            return try { send() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                throw AimogeNoAnswerException.Lost(timedOut = isAimogeTimeout(e))
            }
            }
        """.trimIndent()
        assertEquals(listOf("X:send"), found("X", earlier))
        // A catch with a word for the checker before its name was not seen, and any wrong one could hide behind it.
        assertEquals(listOf("X:send"), found("X", earlier.replace("(e: Exception)", "(@Suppress(\"TooGenericExceptionCaught\") e: Exception)")))
        val now = earlier.replace("{\n    throw", "{\n    if (e is RequestNotSentException) throw NotSent()\n    throw")
        assertEquals(emptyList<String>(), found("X", now))
    }
}
