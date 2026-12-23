package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A service that may answer late or never is waited for only through `ServiceCalls` (a deadline over the whole call, the
 * work apart from the waiter, a cap on works not ended):
 * - every ML Kit / AICore call sits inside an `aiCalls.call { }` (a `withTimeoutOrNull` around a suspend call that does
 *   not see the stop waits past its deadline, and kept nothing from piling up);
 * - the browser's User-Agent (the main thread's answer) is asked only by `FutabaBrowserIdentity`;
 * - every `runBlocking` in the app's code is in the table below, with what it waits on; one that waits for another
 *   thread's answer waits with a deadline.
 */
class ServiceDeadlineArchitectureTest {
    private val modules = listOf("shared", "app-android", "app-wear", "core-wearable", "ai-ort")
    private val files by lazy { modules.flatMap { Konsist.scopeFromProduction(moduleName = it, sourceSetName = "main").files } }

    private val mlKitCall = Regex(
        """\.(checkFeatureStatus|runInference|downloadFeature|checkStatus|generateContent|download)\s*\("""
    )

    @Test fun everyMlKitCallIsInsideTheDeadlinedCalls() {
        val mlKitFiles = files.filter { "com.google.mlkit.genai" in it.text }
        assertTrue("no file calls ML Kit: the search found nothing", mlKitFiles.isNotEmpty())
        val outside = mlKitFiles.flatMap { mlKitCallsOutside(it.nameWithExtension, it.text) }
        assertEquals("ML Kit calls outside aiCalls.call { }", emptyList<String>(), outside)
        val counted = mlKitFiles.sumOf { f -> mlKitCall.findAll(blankCommentsAndStrings(f.text)).count() }
        assertTrue("the ML Kit calls were not found ($counted)", counted >= 8)
    }

    @Test fun theBrowsersUserAgentIsAskedOnlyByTheIdentity() {
        val askers = files.filter { f ->
            f.nameWithExtension != "FutabaBrowserIdentity.kt" && f.nameWithExtension != "PostingBrowser.kt" &&
                Regex("""\b(browser|postingBrowser|current)\??\.userAgent\(\)""").containsMatchIn(blankCommentsAndStrings(f.text))
        }.map { it.nameWithExtension }
        assertEquals(emptyList<String>(), askers)
    }

    /** Every runBlocking of the app's code: the file, how many, and what it waits on. */
    private val runBlockingSites = mapOf(
        "FutabaBrowserIdentity.kt" to Site(1, "the browser's User-Agent, within USER_AGENT_TIMEOUT_MILLIS", deadline = true),
        "FutabaHopInterceptor.kt" to Site(2, "the cookie store (memory and the app's own file), on OkHttp's thread"),
        "AndroidOriginalMediaDataSource.kt" to Site(2, "the media lease (the app's own cache), on the player's thread"),
        "PhoneWatchDataLayerListenerService.kt" to Site(3, "the database gate, the watch reply and the status sent to the watch (until Play " +
            "services took it), each within a deadline", deadline = true),
        "BenchmarkFixtureReceiver.kt" to Site(1, "the benchmark's fixture (debug builds' receiver only)"),
        "WatchAlertNotifier.kt" to Site(1, "the app lock setting, within APP_LOCK_READ_TIMEOUT_MILLIS", deadline = true),
        "WatchDataLayerListenerService.kt" to Site(4, "the snapshot save, the read-aloud save, the ACK and the work a message started " +
            "(the alert, the hiding of titles), each within a deadline", deadline = true),
    )

    private data class Site(val count: Int, val waitsOn: String, val deadline: Boolean = false)

    @Test fun everyRunBlockingIsInTheTableAndThoseWaitingOnAnotherThreadHaveADeadline() {
        val found = files.mapNotNull { f ->
            val n = Regex("""\brunBlocking\s*[({]""").findAll(blankCommentsAndStrings(f.text)).count()
            if (n == 0) null else f.nameWithExtension to n
        }.sumByName()
        assertEquals("runBlocking sites (add a new one to the table with what it waits on)", runBlockingSites.mapValues { it.value.count }, found)
        val withoutDeadline = runBlockingSites.filter { it.value.deadline }.keys.filter { name ->
            val text = files.first { it.nameWithExtension == name }.text
            !Regex("""withTimeout(OrNull)?\s*\(|remainingMillis\(""").containsMatchIn(text)
        }
        assertEquals(emptyList<String>(), withoutDeadline)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            private class MlKitGeminiNanoModelClient(private val summarizer: Summarizer) {
                suspend fun summaryStatus() = summarizer.checkFeatureStatus().awaitOrNull(AI_STATUS_TIMEOUT_MILLIS)
                suspend fun promptStatus() = runSuspendCatchingPreservingCancellation {
                    val promptModel = Generation.getClient()
                    try { promptModel.checkStatus() } finally { promptModel.close() }
                }
                suspend fun inTime() = aiCalls.call(AI_STATUS_TIMEOUT_MILLIS) { summarizer.checkFeatureStatus().await() }
            }
        """.trimIndent()
        assertEquals(2, mlKitCallsOutside("Earlier.kt", earlier).size)
    }

    /** "name:line" of each ML Kit call with no enclosing `aiCalls.call(...) {` block. */
    private fun mlKitCallsOutside(name: String, text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        return mlKitCall.findAll(code).filterNot { insideDeadlinedCall(code, it.range.first) }.map { m ->
            "$name:${code.substring(0, m.range.first).count { it == '\n' } + 1}"
        }.toList()
    }

    private fun insideDeadlinedCall(code: String, at: Int): Boolean {
        var depth = 0
        var i = at
        while (--i >= 0) {
            when (code[i]) {
                '}' -> depth++
                '{' -> if (depth > 0) depth-- else {
                    val before = code.substring(maxOf(0, i - 200), i)
                    if (Regex("""aiCalls\.call\([^()]*\)\s*$""").containsMatchIn(before)) return true
                }
            }
        }
        return false
    }
}
