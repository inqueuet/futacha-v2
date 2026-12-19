package com.valoser.futacha.shared.network.aimoge

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * With no screen to ask, every question an あいもげ write asks is answered no or cancelled: none picks an answer of its
 * own (the first post's close-or-delete choice picked delete, del-or-report picked del). And a screen leaving at any
 * moment of a question never leaves it unanswered, holding the next one.
 */
class AimogePromptsNoHostTest {
    private val choice = AimogeChoiceRequest("aimoge-op-delete", "スレの1レス目", "", listOf("スレを閉じる", "1レス目を削除する"), "実行")

    /** Every question the part asks, by name; a new public ask function not listed here fails [everyQuestionIsListed]. */
    private val questions: Map<String, suspend () -> Any?> = mapOf(
        "ask" to { AimogePrompts.ask(AimogePromptRequest.Confirm("送りますか")) },
        "askChoice" to { AimogePrompts.askChoice(choice) },
        "askDelOrReport" to { AimogePrompts.askDelOrReport() },
    )
    private val no: Map<String, Any?> = mapOf("ask" to false, "askChoice" to null, "askDelOrReport" to null)

    @AfterTest fun clearHook() { AimogePrompts.aHostLeavesAfterPublishForTest = false }

    @Test fun everyQuestionIsListed() {
        val asks = AimogePrompts::class.java.declaredMethods
            .filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && it.name.startsWith("ask") }
            .map { it.name }.toSet()
        assertEquals(questions.keys, asks)
    }

    @Test fun withNoScreenEveryQuestionIsNoOrCancelled() = runTest {
        for ((name, ask) in questions) assertEquals(no[name], withTimeout(5_000) { ask() }, name)
    }

    @Test fun aScreenLeavingJustAfterTheQuestionIsPublishedLeavesItAnswered() = runTest {
        for ((name, ask) in questions) {
            AimogePrompts.attachHost()
            AimogePrompts.aHostLeavesAfterPublishForTest = true
            assertEquals(no[name], withTimeout(5_000) { ask() }, name)
            AimogePrompts.aHostLeavesAfterPublishForTest = false
        }
        // The next question is not held: with a screen again, it is shown and answered.
        AimogePrompts.attachHost()
        try {
            val next = async { AimogePrompts.askChoice(choice) }
            while (AimogePrompts.choice.value == null) yield()
            AimogePrompts.choice.value!!.second.complete(0)
            assertEquals(0, withTimeout(5_000) { next.await() })
        } finally {
            AimogePrompts.detachHost()
        }
    }

    @Test fun aScreenLeavingWhileTheQuestionIsShownCancelsIt() = runTest {
        for ((name, ask) in questions) {
            AimogePrompts.attachHost()
            val asked = async { ask() }
            while (AimogePrompts.current.value == null && AimogePrompts.choice.value == null && AimogePrompts.delChoice.value == null) yield()
            AimogePrompts.detachHost()
            assertEquals(no[name], withTimeout(5_000) { asked.await() }, name)
        }
        assertNull(AimogePrompts.choice.value)
        assertNull(AimogePrompts.delChoice.value)
        assertNull(AimogePrompts.current.value)
    }
}
