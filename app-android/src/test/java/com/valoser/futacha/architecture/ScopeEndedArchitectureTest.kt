package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A scope held by a class (not by an object, a companion object or a file) is ended by that class: the class can be made
 * many times, and work started on a scope no one ends outlives what it was for and piles up. The saved threads'
 * repository is made for each manual save; each made a scope of its own for its clean-ups, never ended, and kept every
 * folder it had queued for ever. A class whose scope lives as long as the process (made once) or whose scope cannot hold
 * work after its end is listed with the reason.
 */
class ScopeEndedArchitectureTest {
    @Test fun aScopeHeldByAClassIsEndedByIt() {
        val held = ProductionCode.files.flatMap { file -> unendedScopes(file.text).map { "${file.nameWithExtension}#$it" } }
        assertTrue("the scopes were found: ${held.size}", held.size >= KEPT.size)
        assertEquals("class scopes no one ends", emptyList<String>(), held.filterNot { it in KEPT })
        assertEquals("stale entries", emptyList<String>(), KEPT.keys.filterNot { it in held })
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            class SavedThreadRepository(private val fileSystem: FileSystem) {
                private val droppedEntryCleanupScope = CoroutineScope(SupervisorJob() + AppDispatchers.io)
                fun schedule() { droppedEntryCleanupScope.launch { } }
            }
            class Ended {
                private val scope = CoroutineScope(SupervisorJob())
                fun close() { scope.cancel() }
            }
            class EndedByItsJob {
                private val life = SupervisorJob()
                private val scope = CoroutineScope(life + Dispatchers.IO)
                fun close() { life.cancel() }
            }
            object Process { private val scope = CoroutineScope(SupervisorJob()) }
            class Holder { companion object { val scope = CoroutineScope(SupervisorJob()) } }
            private val fileScope = CoroutineScope(SupervisorJob())
        """.trimIndent()
        assertEquals(listOf("SavedThreadRepository.droppedEntryCleanupScope"), unendedScopes(earlier))
    }

    private companion object {
        val KEPT = mapOf(
            "WorkQueue.kt#WorkQueue.scope" to
                "its one loop waits on the queue's own channel; every queue is a property of a process-wide owner",
            "NewestWriteQueue.kt#NewestWriteQueue.scope" to
                "its one loop waits on the queue's own signal; every queue is a file-level value or a property of one",
            "BoardRepository.kt#DefaultBoardRepository.closeScope" to "it runs only the repository's own close, which ends",
            "OriginalMediaStore.kt#OriginalMediaStore.cleanupScope" to
                "NonCancellable holds no job: each clean-up runs to its end and nothing stays",
            "OnDeviceAiService.kt#AndroidAiRemoteServiceSession.bindScope" to
                "the one session of the process (a file-level value); a bind runs on it and ends",
            "ServiceCalls.kt#ServiceCalls.works" to "each one is a file-level value (one per service, for the process)",
        )

        private val DECLARATION = Regex("""(?m)^[ \t]*(?:(?:private|internal|public|data|abstract|open|sealed|inner|enum|annotation|value)\s+)*(class|object|interface)\s+(\w+)""")
        private val COMPANION = Regex("""(?m)^[ \t]*(?:(?:private|internal|public)\s+)*companion\s+object\b""")
        private val SCOPE = Regex("""(?m)^[ \t]+(?:(?:private|internal|protected|public)\s+)*val\s+(\w+)\s*(?::\s*CoroutineScope\s*)?=\s*(?:kotlinx\.coroutines\.)?CoroutineScope\(([^\n]*)""")

        /** The scopes held by classes of [source] that the class never cancels, as `Class.scope`. */
        fun unendedScopes(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return SCOPE.findAll(code).mapNotNull { scope ->
                val owner = ownerOf(code, scope.range.first) ?: return@mapNotNull null
                val (kind, name, body) = owner
                if (kind != "class") return@mapNotNull null
                val field = scope.groupValues[1]
                val jobs = Regex("""\b(\w+)\s*\+""").findAll(scope.groupValues[2]).map { it.groupValues[1] }
                    .filter { Regex("""val\s+$it\s*=\s*(?:Supervisor)?Job\(""").containsMatchIn(body) }.toList()
                val ended = (listOf(field) + jobs).any { Regex("""\b$it\.(?:cancel\(|coroutineContext\.cancel)""").containsMatchIn(body) }
                if (ended) null else "$name.$field"
            }.toList()
        }

        /** The innermost class or object whose direct member sits at [at]: its kind, its name and its body. Null otherwise. */
        private fun ownerOf(code: String, at: Int): Triple<String, String, String>? {
            val opens = (DECLARATION.findAll(code).map { Triple(it.range.last + 1, it.groupValues[1], it.groupValues[2]) } +
                COMPANION.findAll(code).map { Triple(it.range.last + 1, "object", "Companion") })
                .filter { it.first < at }.sortedByDescending { it.first }
            for ((afterName, kind, name) in opens) {
                val brace = bodyBrace(code, afterName)?.takeIf { it < at } ?: continue
                var depth = 0
                var end = brace
                var depthAtMember = -1
                while (end < code.length) {
                    if (end == at) depthAtMember = depth
                    when (code[end]) { '{' -> depth++; '}' -> depth-- }
                    if (depth == 0) break
                    end++
                }
                if (end > at) return if (depthAtMember == 1) Triple(kind, name, code.substring(brace, end)) else null
            }
            return null
        }

        /** The brace that opens the body of a declaration whose name ends at [from]: past its constructor's brackets. */
        private fun bodyBrace(code: String, from: Int): Int? {
            var parens = 0
            var at = from
            while (at < code.length) {
                when (code[at]) {
                    '(' -> parens++
                    ')' -> parens--
                    '{' -> if (parens == 0) return at
                    '}' -> if (parens == 0) return null
                    '\n' -> if (parens == 0 && code.substring(at + 1).trimStart().let { next ->
                            !next.startsWith(":") && !next.startsWith(",") && !next.startsWith("{") &&
                                !next.startsWith("where") && !next.startsWith(")")
                        } && code.substring(from, at).trimEnd().let { !it.endsWith(",") && !it.endsWith(":") && !it.endsWith("(") }
                    ) return null
                }
                at++
            }
            return null
        }
    }
}
