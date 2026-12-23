package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A flow shared into a long-lived scope (`shareIn`, `stateIn`) runs on a coroutine of that scope: a failure of its
 * source ends that coroutine with an exception nothing caught, and on Android that ends the process. The app's watched
 * settings were shared that way, and a read that failed five times ended the app. Each such sharing handles a failure
 * first (`endingQuietlyOnFailure`, or a `catch`), or its source cannot fail, for the reason written in [cannotFail].
 */
class SharedFlowFailureArchitectureTest {
    private val sources by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    /** "file:the start of the shared expression" whose source cannot fail, with why. */
    private val cannotFail = mapOf(
        "FutachaAppViewModel.kt:val appLockAttempts" to "AppLockAttemptsStorage.load answers a lock-out when it cannot read; it does not throw",
        "FtutterHtmlSave.kt:val protectedProgress" to "a combination of two StateFlows, which do not fail",
        "AndroidThreadSaveForegroundService.kt:val latest" to "shared into its own coroutineScope: a failure reaches the caller, not an uncaught handler",
    )

    /** The expression a sharing call ends: from its `val` (or the statement's start) to the call. */
    private fun sharings(name: String, text: String): List<Pair<String, String>> =
        Regex("""\.(shareIn|stateIn)\s*\(""").findAll(text).map { call ->
            val before = text.substring(maxOf(0, call.range.first - 1_200), call.range.first)
            // The nearest `val` no deeper than the call's line (a `val` inside the flow's body is not its start).
            val indent = { at: Int -> before.substring(before.lastIndexOf('\n', at - 1) + 1, at).takeWhile { it == ' ' }.length }
            val callIndent = indent(before.length)
            val start = Regex("""(?m)^( *)(?:(?:private|internal|override) )*val """).findAll(before)
                .lastOrNull { it.groupValues[1].length <= callIndent }?.let { it.range.first + it.groupValues[1].length } ?: 0
            val expression = before.substring(start)
            "$name:" + expression.lineSequence().first().substringBefore(":").substringBefore("=").trim() to expression
        }.toList()

    private fun handles(expression: String) = "endingQuietlyOnFailure(" in expression || "eldOnFailure" in expression ||
        "heldAndLogged(" in expression || Regex("""\.catch\s*\{""").containsMatchIn(expression)

    /** Shared with null for "not read yet": a screen waits for the first value, and a source that ended gives none. */
    private fun waitsOnNull(text: String): List<String> = Regex("""\.stateIn\(""").findAll(text).mapNotNull { call ->
        val line = text.substring(call.range.first).lineSequence().first()
        val before = text.substring(maxOf(0, call.range.first - 200), call.range.first)
        line.trim().takeIf { Regex(""",\s*null\s*\)""").containsMatchIn(it) && Regex("""endingQuietlyOnFailure\([^\n]*\)\s*$""").containsMatchIn(before) }
    }.toList()

    @Test fun aValueAScreenWaitsForIsReadAgainAfterAFailure() {
        val waiting = sources.flatMap { (name, text) -> waitsOnNull(text).map { "$name: $it" } }
        assertEquals("ended at a failure, the screen that waits for the value loads for ever: use heldOnFailure", emptyList<String>(), waiting)
        val earlier = """.map<Boolean, Boolean?> { it }
            .endingQuietlyOnFailure(TAG, " ")
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)"""
        assertEquals(1, waitsOnNull(earlier).size)
    }

    @Test fun everySharingHandlesAFailureOfItsSource() {
        val unhandled = sources.flatMap { (name, text) -> sharings(name, text) }
            .filter { (key, expression) -> !handles(expression) && key !in cannotFail }.map { it.first }
        assertEquals(emptyList<String>(), unhandled)
    }

    @Test fun everyNamedSourceStillExists() {
        val all = sources.flatMap { (name, text) -> sharings(name, text) }.map { it.first }.toSet()
        assertEquals(emptySet<String>(), cannotFail.keys - all)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            private val observationScope = CoroutineScope(SupervisorJob() + AppDispatchers.io)
            private fun <T> Flow<T>.shared(): Flow<T> =
                flowOn(AppDispatchers.io).shareIn(observationScope, SharingStarted.WhileSubscribed(0, 0), replay = 1)
        """.trimIndent()
        val found = sharings("AppStateStore.kt", earlier)
        assertEquals(1, found.size)
        assertTrue(!handles(found.single().second))
    }
}
