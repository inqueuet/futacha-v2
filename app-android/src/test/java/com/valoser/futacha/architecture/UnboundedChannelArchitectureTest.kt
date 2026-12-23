package com.valoser.futacha.architecture

import org.junit.Test
import org.junit.Assert.assertEquals

/**
 * A channel without a limit holds everything put in while its reader is stuck (pictures and strokes waiting for a slow
 * storage). Writes that replace each other go through NewestWriteQueue; the ones below hold a list whose length is known
 * before they are made.
 */
class UnboundedChannelArchitectureTest {
    private val ofAKnownLength = mapOf(
        "ImageZipSaveService.kt" to 1, // one entry per picture of the ZIP: files on disk, not bytes
        "ToshiakiMediaSupport.kt" to 2, // the pictures to look at, and an answer for each: two short texts
    )

    @Test fun noChannelIsWithoutALimitUnlessItsLengthIsKnown() {
        val found = ProductionCode.files.map { it.nameWithExtension to Regex("""Channel\.UNLIMITED""").findAll(it.text).count() }
            .filter { it.second > 0 }.sumByName()
        assertEquals(ofAKnownLength, found)
    }
}
