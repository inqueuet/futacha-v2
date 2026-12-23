package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A recursive delete never runs inside a `withTimeout` block: the timeout cancels it half way, the folder is left half
 * deleted (its `metadata.json` maybe already gone), and the delete is told as failed while the index still lists it. A
 * timeout meant for the wait for a lock bounds only the wait (`withStorageLockOrNull`). The saved-thread delete timed the
 * lock wait and the delete together, and the saved-threads screen timed the whole delete at 15 s.
 */
class DeleteUnderTimeoutArchitectureTest {
    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return text.length
    }

    private fun found(name: String, text: String): List<String> = TIMEOUT.findAll(text).flatMap { timeout ->
        val open = text.indexOf('{', timeout.range.last)
        if (open < 0) return@flatMap emptySequence()
        DELETE.findAll(text.substring(open, closing(text, open))).map { "$name: ${it.groupValues[1]}" }
    }.distinct().toList()

    @Test fun noRecursiveDeleteRunsUnderATimeout() {
        val all = ProductionCode.files.flatMap { found(it.nameWithExtension, blankCommentsAndStrings(it.text)) }.toSet()
        assertEquals("recursive deletes inside a withTimeout block", KEPT.keys, all)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val deleteResult = withTimeoutOrNull(storageLockWaitTimeoutMillis) {
                ThreadStorageLockRegistry.withStorageLock(storageLockKey(threadPath)) {
                    deletePath(threadPath)
                }
            }
            Result.success(withTimeout(timeoutMillis) {
                val index = repository.deleteThreadAndLoadIndex(threadId = id, boardId = null).getOrThrow()
            })
        """.trimIndent()
        assertEquals(listOf("X.kt: deletePath", "X.kt: deleteThreadAndLoadIndex"), found("X.kt", blankCommentsAndStrings(earlier)))
        assertEquals(emptyList<String>(), found("X.kt", "withStorageLockOrNull(key, 15_000L) { deletePath(threadPath) }"))
    }

    private companion object {
        val TIMEOUT = Regex("""\bwithTimeout(?:OrNull)?\s*\(""")
        val DELETE = Regex("""\b(deletePath|deleteRecursively|deleteFileRecursively\w*|purgeAllStorage|deleteThread\w*|deleteSaved\w*)\s*\(""")

        /** "file: delete" → why cutting it half way loses nothing. */
        val KEPT = mapOf(
            "HistoryArchiveExportSupport.kt: deleteRecursively" to
                "an unfinished export's own copy, never indexed: what is left is swept by a later export",
            "HistoryArchiveImportSupport.kt: deletePath" to
                "a failed import's folder, never indexed; bounded so the import's finally does not hang on a slow disk",
        )
    }
}
