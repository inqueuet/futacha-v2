package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the watch must be told to keep the person's privacy (that titles are hidden under the app lock) reaches it in
 * every mode, and only when it took it:
 * - such a tell never goes through the sync getter that serves ふたちゃ mode only (`activeManagerOrNull`) or under a
 *   ふたちゃ-mode condition: a watch back in reach while the phone was in another mode kept the titles it was sent;
 * - a lookup of the watches never folds a failed answer into "no watch" (`orEmpty()`, `?: empty…`): a timed-out lookup
 *   counted as every watch having taken the tell, and it was never sent again.
 */
class WatchPrivacyTellArchitectureTest {
    private val privacyTell = Regex("""\btellWatchesTitlesHidden\w*\s*[({]""")

    @Test fun aPrivacyTellIsSentInEveryMode() {
        val gated = ProductionCode.files.filter { it.extension == "kt" }.flatMap { file -> gatedTells(file.name, blankCommentsAndStrings(file.text)) }
        assertEquals(emptyList<String>(), gated)
        val tells = ProductionCode.files.filter { it.extension == "kt" }.sumOf { privacyTell.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("no privacy tell found: the rule checks nothing", tells > 0)
    }

    @Test fun aLookupOfTheWatchesKeepsAFailedAnswer() {
        val folded = ProductionCode.files.filter { it.extension == "kt" }.flatMap { file -> foldedLookups(file.name, blankCommentsAndStrings(file.text)) }
        assertEquals(emptyList<String>(), folded)
    }

    @Test fun theRulesFindTheEarlierCode() {
        val earlier = """
            fun onCapabilityChanged() {
                if (lockKnownSet) {
                    activeManagerOrNull(deadline)?.tellWatchesTitlesHiddenInBackground { lockKnownSet }
                }
                if (isFutachaMode()) manager.tellWatchesTitlesHidden { true }
                managerInAnyModeOrNull(deadline)?.tellWatchesTitlesHiddenInBackground { lockKnownSet }
            }
            private suspend fun v2WatchNodes(): List<Node> {
                val nodes = Wearable.getCapabilityClient(context.applicationContext)
                    .getCapability(WATCH_WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                    .awaitOrNull(WATCH_DATA_LAYER_SEND_TIMEOUT_MILLIS)
                    ?.nodes
                    .orEmpty()
                    .toList()
                return nodes
            }
            private suspend fun typed() = watchNodesFrom(
                Wearable.getCapabilityClient(context).getCapability(X, CapabilityClient.FILTER_REACHABLE).awaitOrNull(1)?.nodes
            )
        """.trimIndent()
        assertEquals(listOf("Old:3", "Old:5"), gatedTells("Old", earlier))
        assertEquals(listOf("Old:9"), foldedLookups("Old", earlier))
    }

    private fun lineOf(code: String, at: Int) = code.substring(0, at).count { it == '\n' } + 1

    /** Tells on the ふたちゃ-only getter, or on a line under a ふたちゃ-mode condition. */
    private fun gatedTells(name: String, code: String): List<String> = privacyTell.findAll(code).mapNotNull { m ->
        val lineStart = code.lastIndexOf('\n', m.range.first) + 1
        val line = code.substring(lineStart, code.indexOf('\n', m.range.first).let { if (it < 0) code.length else it })
        if ("activeManagerOrNull" in line || Regex("""\bisFutachaMode\s*\(""").containsMatchIn(line)) "$name:${lineOf(code, m.range.first)}" else null
    }.toList()

    /** A statement that looks the watches up and folds a failed answer into none. */
    private fun foldedLookups(name: String, code: String): List<String> = Regex("""\.getCapability\s*\(""").findAll(code).mapNotNull { m ->
        val start = code.lastIndexOf('\n', code.lastIndexOf("getCapabilityClient", m.range.first).coerceAtLeast(0)) + 1
        var end = code.indexOf('\n', m.range.first)
        while (end in 0 until code.length - 1 && code.substring(end + 1).trimStart().let { it.startsWith(".") || it.startsWith("?.") }) {
            end = code.indexOf('\n', end + 1).let { if (it < 0) code.length else it }
        }
        val statement = code.substring(start, if (end < 0) code.length else end)
        if (Regex("""\.orEmpty\(\)|\?:\s*empty\w*\(""").containsMatchIn(statement)) "$name:${lineOf(code, start)}" else null
    }.toList()
}
