package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every thread save says what must follow its commit point: `whenWritten`, which the save runs once its record is
 * written, where no cancel or timeout cuts it short. The saves indexed the thread and worded their message after the save
 * returned; a cancel or a timeout that came after the record was written (and before the return) said 「キャンセルしました」
 * or 「タイムアウトしました」 for a save whose record was replaced, and left it out of the index (or, for the history
 * auto-save, left a whole staging folder that nothing removed). A save with nothing to follow passes `whenWritten = {}`
 * and says why.
 *
 * The runner callbacks (`callbacks.saveThread(...)`) pass it on from their own callers.
 */
class ThreadSaveCommitArchitectureTest {
    private val call = Regex("""(\w+)(?:\([^()]*\))?\??\.saveThread\s*\(""")

    private fun argumentsFrom(code: String, open: Int): String {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return code.substring(open, i + 1)
            }
        }
        return code.substring(open)
    }

    private fun found(name: String, code: String): List<String> = call.findAll(code)
        .filter { it.groupValues[1] != "callbacks" }
        .filter { "whenWritten" !in argumentsFrom(code, it.range.last) }
        .map { "$name:${code.substring(0, it.range.first).count { c -> c == '\n' } + 1}" }
        .toList()

    @Test fun everyThreadSaveSaysWhatFollowsItsCommit() {
        val all = ProductionCode.files.filter { it.extension == "kt" }
            .flatMap { found(it.name, blankCommentsAndStrings(it.text)) }
        assertEquals("a thread save without whenWritten: what follows its commit is lost to a late cancel", emptyList<String>(), all)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val ran = runProtectedThreadSave(title, saver.saveProgress) {
                saver.saveThread(page.threadId, boardKey, boardName, boardUrl, title, page.expiresAtLabel,
                    posts, storageOptions = buildManualThreadSaveStorageOptions(boardKey, page.threadId))
            }
            ThreadSaveService(httpClient, fileSystem).saveThread(threadId = threadId, posts = savedPosts)
        """.trimIndent()
        assertEquals(listOf("X:2", "X:5"), found("X", blankCommentsAndStrings(earlier)))
        val now = """
            saver.saveThread(page.threadId, posts, whenWritten = { committed = it })
            callbacks.saveThread(config, whenWritten)
        """.trimIndent()
        assertEquals(emptyList<String>(), found("X", blankCommentsAndStrings(now)))
    }
}
