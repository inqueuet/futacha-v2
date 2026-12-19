package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A lock or a permit is never taken inside a wait that can end early (a timeout, a hop of dispatcher, an interruptible
 * call, a scope racing a newer request): only WaitedLocks does that (`withLockWithin`, `withLockIfHad`,
 * `withPermitWithin`). Taken by hand there, the caller learned it held the lock only from the wait's value, and a cancel
 * just as the lock was granted, or a caller already cancelled, dropped that value: the saved threads' index lock, a
 * board's setup lock, a key of KeyedMutex or a permit of the repository stayed taken for the rest of the process.
 */
class WaitedLocksArchitectureTest {
    /** Waits that can end, or drop the value of their block, while the block's lock is granted. */
    private val waits = Regex(
        """\b(withTimeout|withTimeoutOrNull|withContext|runInterruptible|coroutineScope|supervisorScope|unlessNewerAsked|select)\b"""
    )
    private val taking = Regex("""\.(lock|acquire)\(\s*\)""")

    /** Files allowed, each with why. */
    private val allowed = mapOf(
        "WaitedLocks.kt" to "the part",
        // Its semaphore is made inside that scope and goes with it, so a permit the scope's end drops is no one else's.
        "ImageZipSaveService.kt" to "a semaphore local to the scope it is taken in",
    )

    @Test fun noLockIsTakenInsideAWaitThatCanEnd() {
        val files = ProductionCode.files
        assertTrue("the scope is the production code (${files.size} files)", files.size > 1000)
        val found = files.filter { it.nameWithExtension !in allowed }.flatMap { file ->
            takenInsideAWait(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("locks or permits taken inside a wait (use WaitedLocks)", emptyList<String>(), found)
    }

    @Test fun everyAllowedFileStillTakesOne() {
        allowed.keys.filter { it != "WaitedLocks.kt" }.forEach { name ->
            val file = ProductionCode.files.single { it.nameWithExtension == name }
            assertTrue("$name is allowed for a reason it still has", taking.containsMatchIn(blankCommentsAndStrings(file.text)))
        }
    }

    /** The rule finds the code it replaced. */
    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = listOf(
            // The saved threads' index.
            """
            val acquired = withTimeoutOrNull(INDEX_LOCK_WAIT_TIMEOUT_MILLIS) {
                indexMutex.lock()
                indexLocked = true
                true
            } == true
            """,
            // KeyedMutex.
            "locked = withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) { entry.mutex.lock(); true } == true",
            // The repository's permits.
            """
            val acquired = withTimeoutOrNull(semaphoreTimeoutMillis.coerceAtLeast(1L)) {
                semaphore.acquire()
                permitHeld = true
                true
            } == true
            """,
            // The shared font.
            """
            val _ = unlessNewerAsked(asked) {
                compatCustomFontLock.lock()
                locked = true
            }
            """,
        )
        earlier.forEach { code -> assertEquals(code.trim(), 1, takenInsideAWait(code).size) }
        assertEquals(emptyList<Int>(), takenInsideAWait("mutex.lock()\ntry { work() } finally { mutex.unlock() }"))
        assertEquals(emptyList<Int>(), takenInsideAWait("mutex.withLockWithin(10) { work() }"))
    }

    /** Lines of [code] where a lock or a permit is taken inside the braces of a call to one of [waits]. */
    private fun takenInsideAWait(code: String): List<Int> = waits.findAll(code).flatMap { call ->
        val open = blockAfter(code, call.range.last + 1) ?: return@flatMap emptySequence()
        val close = matching(code, open)
        taking.findAll(code.substring(open, close)).map { take -> code.substring(0, open + take.range.first).count { it == '\n' } + 1 }
    }.distinct().toList()

    /** The `{` of the block the call at [from] takes: `name {`, or `name(arguments) {` on the same line; null otherwise. */
    private fun blockAfter(code: String, from: Int): Int? {
        var i = from
        fun skipSpaces() { while (i < code.length && (code[i] == ' ' || code[i] == '\t')) i++ }
        skipSpaces()
        if (i < code.length && code[i] == '(') {
            var depth = 0
            while (i < code.length) {
                if (code[i] == '(') depth++
                if (code[i] == ')' && --depth == 0) break
                i++
            }
            i++
            skipSpaces()
        }
        return i.takeIf { it < code.length && code[it] == '{' }
    }

    private fun matching(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return code.length
    }
}
