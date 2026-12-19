package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The in-app update controller lives as long as its activity, and Play answers later: every Play listener there (in
 * `PlayCoreUpdates`, the one part that calls Play) checks `destroyed`, in its own block or in a function it hands the
 * answer to that checks it (the completion failure offered "try again" on a dead screen).
 */
class PlayCallbackAfterDestroyArchitectureTest {
    private val listener = Regex("""\.addOn(?:Success|Failure|Complete|Canceled)Listener\s*(\{|\(::(\w+)\))""")

    @Test fun everyUpdateListenerChecksDestroyedFirst() {
        val file = ProductionCode.files.single { it.nameWithExtension == "AndroidInAppUpdateController.kt" }
        val code = blankCommentsAndStrings(file.text)
        val found = listener.findAll(code).toList()
        assertTrue("no listener found: the rule looks at nothing", found.size >= 4)
        assertEquals("check destroyed first", emptyList<Int>(), unguarded(code))
    }

    @Test fun theRuleFindsTheEarlierCompletionFailure() {
        val earlier = """
            fun completeFlexibleUpdate() {
                appUpdateManager.completeUpdate()
                    .addOnFailureListener { error ->
                        Logger.w(TAG, "x")
                        onFlexibleUpdateCompletionFailed()
                    }
            }
            private fun onResult(code: Int) {
                if (destroyed) return
            }
            fun other() { task.addOnSuccessListener(::onResult) }
        """.trimIndent()
        assertEquals(listOf(3), unguarded(earlier))
    }

    /** Lines of listeners that neither check `destroyed` in their block nor hand off to a function checking it first. */
    private fun unguarded(code: String): List<Int> {
        // A function that returns when destroyed (after resetting its own flags, as onUpdateInfo does).
        val guardedFunctions = Regex("""fun\s+(\w+)\s*\([^)]*\)[^{]*\{""").findAll(code).filter { declared ->
            "if (destroyed) return" in code.substring(declared.range.last, close(code, declared.range.last) + 1)
        }.map { it.groupValues[1] }.toSet()
        return listener.findAll(code).filter { found ->
            if (found.groupValues[1] == "{") {
                val block = code.substring(found.range.last, close(code, found.range.last) + 1)
                "destroyed" !in block && guardedFunctions.none { Regex("""(?<![\w.])$it\s*\(""").containsMatchIn(block) }
            } else found.groupValues[2] !in guardedFunctions
        }.map { found -> code.substring(0, found.range.first).count { it == '\n' } + 1 }.toList()
    }

    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return code.length - 1
    }
}
