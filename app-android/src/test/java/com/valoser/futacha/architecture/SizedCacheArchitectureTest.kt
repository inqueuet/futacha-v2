package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A memory cache under a byte limit evicts only through `SizedLru`, which checks that the one item fits before it pushes
 * anything out: the two hand-written caches of thread bodies evicted first, so one body over the limit emptied them and
 * was then dropped itself. A loop that evicts against a byte limit (`while (... Bytes ... > max...)`, or a number written
 * out) is allowed only there.
 */
class SizedCacheArchitectureTest {
    private val evictionLoop = Regex("""while\s*\([^{]*\w*Bytes[^{]*>=?\s*(?:(?:max|MAX)\w*|\d)""")

    @Test fun onlyTheSharedPartEvictsAgainstAByteLimit() {
        val found = ProductionCode.files.filter { evictionLoop.containsMatchIn(blankCommentsAndStrings(it.text)) }
            .map { it.nameWithExtension }.sorted()
        assertTrue("the shared part is not found: the rule looks at nothing", "SizedLru.kt" in found)
        assertEquals(listOf("SizedLru.kt"), found)
    }

    @Test fun theRuleFindsTheFormsItForbids() {
        assertTrue(evictionLoop.containsMatchIn("while (entries.size > maxEntries || estimatedBytes > maxBytes) {"))
        assertTrue(evictionLoop.containsMatchIn("while (entries.isNotEmpty() && (entries.size >= maxEntries || totalBytes + entryBytes > maxBytes)) {"))
        assertTrue(evictionLoop.containsMatchIn("while (cache.size > 512 || cachedBytes > 2 * 1024 * 1024) {"))
        assertTrue(!evictionLoop.containsMatchIn("if (currentBytes + unitBytes > maxBytes) {"))
    }
}
