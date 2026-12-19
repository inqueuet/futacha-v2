package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Gemini 12-07 H-07: the phone's watch alert carried the bridge tag in every run, so a watch with the app left it out of
// bridging even when nothing was sent to the watch (every run but the futacha catalog patrol) and showed no alert.
class WatchAlertBridgeTagTest {
    private val notifier = File("src/main/java/com/valoser/futacha/WatchAlertNotifier.kt").readText()
    private val worker = File("src/main/java/com/valoser/futacha/HistoryRefreshWorker.kt").readText()

    @Test fun theTagIsSetOnlyWhenTheCallerSaysTheWatchShowsItsOwn() {
        val signature = notifier.substringAfter("fun notifyMatches(").substringBefore("): Boolean")
        assertTrue("off unless the caller says so", signature.contains("watchShowsItsOwn: Boolean = false"))
        val tag = notifier.indexOf("setBridgeTag(")
        val guard = notifier.lastIndexOf("if (watchShowsItsOwn) {", tag)
        assertTrue(tag > 0 && guard > 0)
        assertTrue("nothing between the guard and the tag closes it", !notifier.substring(guard, tag).contains("}"))
        // The only other one is the copy made when the lock is set: it keeps the tag the shown alert already had.
        val others = Regex("""setBridgeTag\(""").findAll(notifier).map { it.range.first }.filter { it != tag }.toList()
        assertEquals("one more bridge tag, in the hidden copy", 1, others.size)
        val copy = notifier.substring(notifier.lastIndexOf("WearableExtender(shown).bridgeTag?.let { tag ->", others.single()), others.single())
        assertTrue("the copy sets only the tag the shown alert carried", copy.isNotEmpty() && !copy.contains("}"))
    }

    @Test fun onlyTheRunThatSentTheWatchItsAlertSaysSo() {
        val send = worker.indexOf("watchSyncManager.sendWatchAlert(newMatches)")
        val notify = worker.indexOf("notifyAlongsideWatchSend(watchSend,")
        assertTrue("the send comes first", send in 1 until notify)
        assertEquals("only one call says so", 1, Regex("watchShowsItsOwn = ").findAll(worker).count())
    }
}
