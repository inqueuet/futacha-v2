package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A function whose description promises that a failure is recorded, not thrown, touches the stored state (`storage.`)
 * only inside the step that records (`runStorageMutation`, `runReportedMutation`): one read before that step (the
 * board list read before its update) threw a failed read into callers that expected a Boolean answer.
 */
class RecordedNotThrownArchitectureTest {
    @Test fun aPromiseNotToThrowKeepsEveryStorageCallInsideTheRecordedStep() {
        val promised = ProductionCode.files.flatMap { file -> promisedFunctions(file.text).map { file.nameWithExtension to it } }
        assertTrue("the promised functions are found", promised.size >= 2)
        val open = promised.filter { (_, body) -> storageOutsideTheStep(body) }.map { (name, body) -> "$name: ${body.lineSequence().first().trim()}" }
        assertEquals("storage touched outside the recorded step", emptyList<String>(), open)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            /** Whether the change was saved (a failure is recorded, not thrown). */
            suspend fun updateBoards(transform: (List<B>) -> List<B>): Boolean {
                boardsMutex.withLock {
                    val stored = storage.boardsJson.first()
                    var saved = false
                    runStorageMutation("updateBoards", { "Failed" }, {}, false) {
                        storage.updateBoardsJson(encode(transform(decode(stored))))
                        saved = true
                    }
                    return saved
                }
            }
        """.trimIndent()
        val bodies = promisedFunctions(earlier)
        assertEquals(1, bodies.size)
        assertTrue(storageOutsideTheStep(bodies.single()))
        val now = earlier.replace("    val stored = storage.boardsJson.first()\n", "").replace("decode(stored)", "decode(storage.boardsJson.first())")
        assertTrue(!storageOutsideTheStep(promisedFunctions(now).single()))
    }

    companion object {
        private val PROMISE = Regex("""recorded[^*]{0,60}not thrown""")
        private val STEP = Regex("""\b(runStorageMutation|runReportedMutation)\(""")

        /** The text of each function (its head to its body's end) whose KDoc promises a failure is recorded, not thrown. */
        fun promisedFunctions(source: String): List<String> {
            val blank = blankCommentsAndStrings(source)
            return Regex("""/\*\*(.*?)\*/""", RegexOption.DOT_MATCHES_ALL).findAll(source)
                .filter { PROMISE.containsMatchIn(it.groupValues[1].replace(Regex("""\s+\*?\s*"""), " ")) }
                .mapNotNull { doc ->
                    val head = blank.indexOf("fun ", doc.range.last).takeIf { it >= 0 } ?: return@mapNotNull null
                    val open = bodyStart(blank, head) ?: return@mapNotNull null
                    blank.substring(head, closing(blank, open) + 1)
                }.toList()
        }

        /** Where the body begins: the first `{` or `=` at depth 0 after the parameter list. */
        private fun bodyStart(text: String, head: Int): Int? {
            var depth = 0
            var i = text.indexOf('(', head)
            while (i in text.indices) {
                when (text[i]) {
                    '(' -> depth++
                    ')' -> { depth--; if (depth == 0) break }
                }
                i++
            }
            while (++i < text.length) if (text[i] == '{' || text[i] == '=') return i
            return null
        }

        /** The end of the function body that starts at [start]: a block's closing brace, or an expression's last line. */
        private fun closing(text: String, start: Int): Int {
            if (text[start] == '{') return matching(text, start)
            // An expression body: up to the next declaration at the same indent or less.
            val end = Regex("""\n {0,4}(?:/\*\*|@|(?:override |private |internal |public )?(?:suspend )?fun |val |var |})""").find(text, start)
            return (end?.range?.first ?: text.length) - 1
        }

        private fun matching(text: String, open: Int): Int {
            var depth = 0
            for (i in open until text.length) {
                if (text[i] == '{') depth++ else if (text[i] == '}') { depth--; if (depth == 0) return i }
            }
            return text.length - 1
        }

        /** [body] touches `storage.` outside the lambdas given to the recording steps. */
        fun storageOutsideTheStep(body: String): Boolean {
            val out = StringBuilder(body)
            STEP.findAll(body).forEach { step ->
                // The step's lambda: the first `{` after its call that is not inside its parentheses' own lambdas counts
                // too, so every brace block from the call to the end of its trailing lambda is blanked.
                var depth = 0
                var i = step.range.last
                while (i < body.length) {
                    when (body[i]) { '(' -> depth++; ')' -> depth-- }
                    if (depth == 0) break
                    i++
                }
                val lambda = body.indexOf('{', i).takeIf { it >= 0 && body.substring(i + 1, it).isBlank() } ?: return@forEach
                val end = matching(body, lambda)
                for (k in step.range.first..end) if (out[k] != '\n') out.setCharAt(k, ' ')
            }
            return "storage." in out.toString()
        }
    }
}
