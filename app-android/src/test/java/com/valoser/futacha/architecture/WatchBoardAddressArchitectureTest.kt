package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One board's address comes to the watch in several forms (its list's, a history row's), so an address is never a key
 * nor compared as text there: a board added on the phone made every reply count of its threads start again at zero, and
 * the thread open on the watch was not found. A thread is named by `watchNewReplyKey` or `WatchThreadKey`.
 */
class WatchBoardAddressArchitectureTest {
    private val raw = Regex("""\bboardUrl\b\s*(?:(?:==|!=)(?!\s*null\b)|in\b)|(?:==|!=)\s*[\w.]*\bboardUrl\b(?!\s*==\s*null)|\b(?:associateBy|groupBy|distinctBy)\s*\{\s*[\w.]*boardUrl""")
    private val rawKey = Regex(""""[^"\n]*\$\{?[\w.]*\bboardUrl\b""")

    private fun found(source: String): List<String> =
        raw.findAll(blankCommentsAndStrings(source)).map { it.value }.toList() +
            source.lineSequence().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }
                .mapNotNull { rawKey.find(it)?.value }

    @Test fun noBoardAddressIsAKeyOrComparedOnTheWatch() {
        val watch = ProductionCode.files.filter { "/app-wear/" in it.path.replace('\\', '/') }
        assertTrue("found only ${watch.size} files of the watch", watch.size >= 20)
        assertTrue(watch.any { "boardUrl" in it.text })
        assertEquals(emptyList<String>(), watch.flatMap { file -> found(file.text).map { "${file.nameWithExtension}: $it" } })
    }

    @Test fun theRuleFindsTheEarlierKeys() {
        assertEquals(1, found("threads.firstOrNull { it.boardUrl == asked }").size)
        assertEquals(1, found("val key = \"\${thread.boardUrl}#\${thread.threadId}\"").size)
        assertEquals(1, found("if (now.boardUrl != other) clear()").size)
        assertEquals(1, found("if (boardUrl == null) return null\nthreads.firstOrNull { it.boardUrl == boardUrl }").size)
        assertEquals(0, found("if (boardUrl == null || threadId == null) return null\nval key = watchNewReplyKey(boardUrl, threadId)").size)
    }
}
