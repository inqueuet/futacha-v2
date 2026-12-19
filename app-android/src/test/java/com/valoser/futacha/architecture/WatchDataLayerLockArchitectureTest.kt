package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every write of the phone's Data Layer that can carry titles (`putDataItem`) reads the app lock as it is right before
 * the write, not only as it was when what it writes was made (CLAUDE.md, cross-component 4): the snapshot with the
 * snapshot (its watch list and its history) goes through `asAllowedNow` before it is encoded and is checked again before it is written. The
 * watch list was built before the previews were read, and a lock set meanwhile reached the watch only after the list with
 * its titles. A write without such a check fails here until it is listed with the reason it carries no titles.
 *
 * Nothing between the last check and the write may wait (a suspending function of the same file, a lock, a delay, a
 * switch of thread): the snapshot's write registered its acknowledgement behind a Mutex after the check, and a lock set
 * while it waited there reached the watch only after the titles.
 */
class WatchDataLayerLockArchitectureTest {
    /** Function → why its write carries no titles for the writes that need no check. */
    private val noTitles = mapOf(
        "sendReadAloudStatusUpdate" to "the reading's position on the phone: ids and counts only, as the snapshot's own threads (the lock hides the list and the alerts, not the history's sync)",
        "sendSnapshotAck" to "the watch's acknowledgement of a snapshot: its id only",
    )

    private val files by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    @Test fun everyDataLayerWriteReadsTheLockRightBeforeIt() {
        val writes = files.flatMap { (name, code) -> writesOf(code).map { name to it } }
        assertTrue("the snapshot's write is seen", writes.any { it.second.function == "sendSnapshot" })
        val unchecked = writes.filterNot { (_, w) -> w.checked && w.waitsAfterCheck.isEmpty() || w.function in noTitles }
            .map { (name, w) -> "$name: ${w.function}" + w.waitsAfterCheck.joinToString(prefix = " waits on ").takeIf { w.checked }.orEmpty() }
        assertEquals("Data Layer writes that do not read the lock right before them", emptyList<String>(), unchecked)
        val stale = noTitles.keys - writes.map { it.second.function }.toSet()
        assertEquals("listed writes that are gone", emptySet<String>(), stale)
    }

    @Test fun theCheckFindsWhatItLooksFor() {
        val checked = "    private suspend fun sendSnapshot(s: S): Boolean {\n val a = s.asAllowedNow(h())\n val e = enc(a)\n" +
            " if (e.asAllowedNow(h()) != e) return false\n client.putDataItem(r)\n }\n"
        val before = "    private suspend fun sendSnapshot(s: S): Boolean {\n val e = enc(s)\n client.putDataItem(r)\n }\n"
        val onlyBeforeEncoding = "    private suspend fun sendSnapshot(s: S): Boolean {\n val a = s.asAllowedNow(h())\n client.putDataItem(enc(a))\n }\n"
        assertEquals(listOf(Write("sendSnapshot", true)), writesOf(checked))
        assertEquals(listOf(Write("sendSnapshot", false)), writesOf(before))
        assertEquals(listOf(Write("sendSnapshot", false)), writesOf(onlyBeforeEncoding))
        val waitsAfter = "    private suspend fun register(id: String) { m.withLock { } }\n" +
            "    private suspend fun sendSnapshot(s: S): Boolean {\n val a = s.asAllowedNow(h())\n val e = enc(a)\n" +
            " if (e.asAllowedNow(h()) != e) return false\n register(id)\n mutex.withLock { }\n client.putDataItem(r)\n }\n"
        assertEquals(listOf(Write("sendSnapshot", true, listOf("register", "withLock"))), writesOf(waitsAfter))
        val waitsBefore = "    private suspend fun register(id: String) { }\n" +
            "    private suspend fun sendSnapshot(s: S): Boolean {\n val a = s.asAllowedNow(h())\n val e = enc(a)\n register(id)\n" +
            " if (e.asAllowedNow(h()) != e) return false\n client.putDataItem(r)\n }\n"
        assertEquals(listOf(Write("sendSnapshot", true)), writesOf(waitsBefore))
    }

    private data class Write(val function: String, val checked: Boolean, val waitsAfterCheck: List<String> = emptyList())

    /** Calls that can wait: the suspending functions declared in the same file, and the library's own. */
    private fun waitsIn(code: String): Set<String> =
        Regex("""\bsuspend\s+fun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""").findAll(code).map { it.groupValues[1] }.toSet() +
            setOf("withLock", "withContext", "delay", "await", "awaitOrNull", "yield", "join", "lock", "acquire")

    /** Each `.putDataItem(` with the function around it, and whether the lock is applied twice in it before the write. */
    private fun writesOf(code: String): List<Write> = Regex("""\.putDataItem\(""").findAll(code).map { call ->
        val head = Regex("""\bfun\s+(\w+)\s*\(""").findAll(code.substring(0, call.range.first)).lastOrNull()
        val body = if (head == null) "" else code.substring(head.range.first, call.range.first)
        val checks = Regex("""asAllowedNow\(""").findAll(body).toList()
        val afterLastCheck = checks.lastOrNull()?.let { body.substring(it.range.last) }.orEmpty()
        val waits = waitsIn(code)
        val waiting = Regex("""\b(\w+)\s*[({]""").findAll(afterLastCheck).map { it.groupValues[1] }.filter { it in waits }.distinct().toList()
        Write(head?.groupValues?.get(1) ?: "?", checks.size >= 2, waiting)
    }.toList()
}
