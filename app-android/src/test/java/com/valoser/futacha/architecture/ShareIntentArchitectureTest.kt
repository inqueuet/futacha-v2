package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A share with another app is started only by the share part (`ToshiakiShareLauncher.kt`'s ShareLauncher), which makes
 * the file's address on the IO thread and answers every share with a ShareOutcome. No clip asks a provider for its type
 * (`ClipData.newUri` does, on the caller's thread: a slow cloud folder stopped the screen). Before, the share was
 * made in the click, and a refused file was only logged.
 */
class ShareIntentArchitectureTest {
    private val files by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    @Test fun sharesStartOnlyInTheSharePartAndNoClipAsksAProvider() {
        val starts = files.filter { (_, code) -> Regex("""Intent\(\s*Intent\.ACTION_SEND\b""").containsMatchIn(code) }.map { it.first }
        assertTrue("the share part is seen", "ToshiakiShareLauncher.kt" in starts)
        assertEquals("shares started outside the share part", listOf("ToshiakiShareLauncher.kt"), starts.distinct())
        val asking = files.filter { (_, code) -> "ClipData.newUri(" in code }.map { it.first }
        assertEquals("clips that ask a provider for their type", emptyList<String>(), asking)
    }
}
