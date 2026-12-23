package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Two promises of the shared original files.
 *
 * A whole original is read by `Lease.readWhole`, which reads in pieces. `readAt` takes one part of at most 2 MiB: a
 * reader that asked it for the whole file refused every cached picture over that, so 「画像をコピー」 failed each time.
 *
 * And the source tells a caller that was not cancelled a failure (`OriginalMediaInvalidated`), never a cancellation: a
 * save whose original was dropped by a cache clear ended as if the person had stopped it.
 */
class OriginalWholeReadArchitectureTest {
    private val positionalRead = Regex("""\.\s*readAt\s*\(""")
    private val madeCancel = Regex("""\bCancellationException\s*\(""")

    /** Readers of a part at a position, each asked for its size by a player or a parser. */
    private val positionalReaders = setOf(
        "AndroidOriginalMediaDataSource.kt", // the player asks for a part at a time, into its own buffer
    )

    private fun code(text: String) = blankCommentsAndStrings(text)

    @Test fun onlyAPositionalReaderReadsAPart() {
        val readers = ProductionCode.files.filter { positionalRead.containsMatchIn(code(it.text)) }.map { it.nameWithExtension }.toSet()
        assertEquals("a whole original is read by Lease.readWhole", positionalReaders, readers)
    }

    @Test fun theSourceMakesACancelOnlyInsideItsOwnDownloadJob() {
        val sources = ProductionCode.files.filter { it.packagee?.name == "com.valoser.futacha.shared.media.source" }
        assertTrue("the media source files were not found", sources.any { it.nameWithExtension == "OriginalMediaStore.kt" })
        val made = sources.flatMap { file -> madeCancel.findAll(code(file.text)).map { file.nameWithExtension } }
        // ensureCurrentLocked: it runs in the download's job only, which it ends.
        assertEquals("a dropped original is OriginalMediaInvalidated to the caller", listOf("OriginalMediaStore.kt"), made)
    }

    @Test fun theRuleSeesTheEarlierCode() {
        assertTrue(positionalRead.containsMatchIn("lease.readAt(0L, lease.info.sizeBytes.toInt())"))
        assertTrue(madeCancel.containsMatchIn(code("""throw CancellationException("Original media request invalidated")""")))
    }
}
