package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A copy made public (a gallery row, a Downloads row: every file that publishes a pending MediaStore row) checks what it
 * copied with `copyCounted`: `InputStream.copyTo` alone published an empty or cut picture as saved. A new place that
 * publishes a row falls under this rule by itself.
 */
class PublicCopyArchitectureTest {
    private val publishers by lazy {
        ProductionCode.files.filter { "IS_PENDING" in it.text }
            .associate { it.nameWithExtension to blankCommentsAndStrings(it.text) }
    }

    @Test fun everyPublicCopyChecksWhatItCopied() {
        assertTrue("no publishing file found: the rule looks at nothing", publishers.isNotEmpty())
        val bare = publishers.filter { (_, code) -> Regex("""\.copyTo\(""").containsMatchIn(code) }.keys.sorted()
        assertEquals("public copies that do not check their count (use copyCounted)", emptyList<String>(), bare)
        val unchecked = publishers.filter { (_, code) -> "copyCounted(" !in code }.keys.sorted()
        assertEquals("files that publish a row without copyCounted", emptyList<String>(), unchecked)
    }
}
