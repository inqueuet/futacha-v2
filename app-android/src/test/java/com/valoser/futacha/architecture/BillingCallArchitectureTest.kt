package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every call into Play Billing's client is inside a `try` or a `runCatching`: a call Play refuses at once throws, and a
 * consume that threw left its purchase in flight (the flow waited for an answer that never came, and the close waited
 * out its deadline). Found by the calls' receiver, `billingClient.`, in every file that has one.
 */
class BillingCallArchitectureTest {
    @Test fun everyBillingCallIsGuarded() {
        val files = ProductionCode.files.filter { "billingClient." in it.text }
        assertTrue("no Play Billing client found: the rule looks at nothing", files.isNotEmpty())
        val bare = files.flatMap { file -> unguarded(file.text).map { "${file.nameWithExtension}:$it" } }
        assertEquals("guard these Play Billing calls", emptyList<String>(), bare)
    }

    @Test fun theRuleFindsTheEarlierConsume() {
        val earlier = """
            fun consume() {
                runCatching { billingClient.endConnection() }
                try {
                    billingClient.launchBillingFlow(activity, params)
                } catch (e: Exception) {}
                billingClient.consumeAsync(params) { result, _ -> done(result) }
            }
        """.trimIndent()
        assertEquals(listOf(6), unguarded(earlier))
    }

    /** Lines of `billingClient.` calls not inside the braces of a `try` or a `runCatching`. */
    private fun unguarded(text: String): List<Int> {
        val code = blankCommentsAndStrings(text)
        val guards = Regex("""\b(?:try|runCatching)\s*\{""").findAll(code).map { it.range.last to close(code, it.range.last) }.toList()
        return Regex("""\bbillingClient\.\w+\s*\(""").findAll(code)
            .filter { call -> guards.none { (open, end) -> call.range.first in open..end } }
            .map { call -> code.substring(0, call.range.first).count { it == '\n' } + 1 }
            .toList()
    }

    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return code.length
    }
}
