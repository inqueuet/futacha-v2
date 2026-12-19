package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every snapshot the phone writes for the watch is built and sent in the one snapshot queue (WatchSyncManager's
 * sendInTurn): the automatic sends and the watch's requests were sent side by side, so an older snapshot could land
 * last. A write of the snapshot's data item anywhere else fails here.
 */
class WatchSnapshotOrderArchitectureTest {
    private val sends = Regex("""(?<!fun )\bsendSnapshot\s*\(""")

    @Test fun theSnapshotIsSentOnlyInItsQueue() {
        val callers = ProductionCode.files.filter { sends.containsMatchIn(AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(it.text)) }
        assertEquals(listOf("WatchSyncManager.kt"), callers.map { it.nameWithExtension })
        val code = AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(callers.single().text)
        assertEquals("one call, inside the queue's work", 1, sends.findAll(code).count())
        assertTrue(Regex("""snapshotSends\.run\([^)]*\)\s*\{\s*sendSnapshot\(build\(\)\)""").containsMatchIn(code))
    }

    @Test fun theRuleFindsASendBesideTheQueue() {
        val earlier = "private suspend fun send() { sendSnapshot(buildSnapshot()) }\nprivate suspend fun sendSnapshot(s: WatchSnapshot) = true"
        assertEquals(1, sends.findAll(earlier).count())
    }
}
