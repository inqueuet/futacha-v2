package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every Data Layer item the phone writes for the watch carries state (the snapshot, the read-aloud status), and a write
 * the Data Layer does not take is tried again: each call of a function that writes one is inside a
 * [retryLatestWatchSend] block, or inside a function that is itself called only so, or answers a request the watch
 * makes again ([answersARequest]). Before, a failed read-aloud send was only left unrecorded, nothing sent it again until
 * the status changed, and a last "stopped" was never repeated.
 */
class WatchStateSendRetryArchitectureTest {
    /** Functions whose sends are tried again by the one who asked, with the reason. */
    private val answersARequest = mapOf(
        "sendCurrentSnapshot" to "answers the watch's snapshot request; the watch asks again when no acknowledgement comes",
    )

    private val function = Regex("""\bfun\s+(?:[A-Za-z_.<>]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

    @Test fun everyStateWriteForTheWatchIsTriedAgain() {
        val sync = ProductionCode.files.single { it.nameWithExtension == "WatchSyncManager.kt" }
        val code = AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(sync.text)
        val (writers, escapes) = escapes(code)
        assertEquals("the writers of the snapshot and the read-aloud status", setOf("sendSnapshot", "sendReadAloudStatusUpdate"), writers)
        assertEquals("a write for the watch that no retry carries", emptyList<String>(), escapes)
    }

    @Test fun theRuleFindsASendThatIsNotTriedAgain() {
        val earlier = """
            class Sync {
                private fun launchReadAloudCollector() = scope.launch {
                    flow.collect { status -> if (sendReadAloudStatusUpdate(status)) last = status }
                }
                private fun startCollectors() { job = launchReadAloudCollector() }
                private suspend fun sendReadAloudStatusUpdate(status: S?): Boolean = client.putDataItem(request).ok
            }
        """.trimIndent()
        assertEquals(listOf("startCollectors"), escapes(earlier).second.map { it.substringBefore(":") })
        val fixed = """
            class Sync {
                private fun launchReadAloudCollector() = scope.launch {
                    flow.collectLatest { status -> retryLatestWatchSend(5, ::pause) { sendReadAloudStatusUpdate(status) } }
                }
                private fun startCollectors() { job = launchReadAloudCollector() }
                private suspend fun sendReadAloudStatusUpdate(status: S?): Boolean = client.putDataItem(request).ok
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), escapes(fixed).second)
        // A caller of the same name as a call on another receiver is still followed to its end.
        val sameName = """
            class Sync {
                fun start() { if (ready) startCollectors() else check.start() }
                private fun launchReadAloudCollector() = scope.launch {
                    flow.collect { status -> if (sendReadAloudStatusUpdate(status)) last = status }
                }
                private fun startCollectors() { job = launchReadAloudCollector() }
                private suspend fun sendReadAloudStatusUpdate(status: S?): Boolean = client.putDataItem(request).ok
            }
        """.trimIndent()
        assertEquals(listOf("start"), escapes(sameName).second.map { it.substringBefore(":") })
    }

    /** The functions that write an item, and each function reached by their calls outside any retry with no caller left. */
    private fun escapes(code: String): Pair<Set<String>, List<String>> {
        val writers = Regex("""\bputDataItem\s*\(""").findAll(code).mapNotNull { ownerOf(code, it.range.first) }.toSet()
        val escapes = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val todo = ArrayDeque(writers)
        while (todo.isNotEmpty()) {
            val name = todo.removeFirst()
            if (!seen.add(name)) continue
            // A call of this file's function: not one on another receiver (`job.start()` is no call of `start`), and not
            // one from inside itself (a function that only calls itself has no caller left here).
            val calls = Regex("""(?<!fun )(?<![.\w])$name\s*[({]""").findAll(code).map { it.range.first }
                .filter { ownerOf(code, it) != name }.toList()
            if (calls.isEmpty()) escapes += "$name: called with no retry around it"
            for (at in calls) {
                if (insideARetry(code, at)) continue
                val owner = ownerOf(code, at)
                when {
                    owner == null -> escapes += "$name: called outside any function"
                    owner in answersARequest -> Unit
                    else -> todo += owner
                }
            }
        }
        return writers to escapes
    }

    private fun ownerOf(code: String, at: Int): String? = function.findAll(code.substring(0, at)).lastOrNull()?.groupValues?.get(1)

    /** Whether [at] lies inside the block of a `retryLatestWatchSend(...) { }` call. */
    private fun insideARetry(code: String, at: Int): Boolean =
        Regex("""\bretryLatestWatchSend\s*\(""").findAll(code.substring(0, at)).any { call ->
            if (code.substring(0, call.range.first).trimEnd().endsWith("fun")) return@any false
            val open = code.indexOf('{', call.range.last)
            if (open !in 0 until at) return@any false
            var depth = 0
            for (k in open until at) {
                when (code[k]) {
                    '{' -> depth++
                    '}' -> if (--depth == 0) return@any false
                }
            }
            depth > 0
        }
}
