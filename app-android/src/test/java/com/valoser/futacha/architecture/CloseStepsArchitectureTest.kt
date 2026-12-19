package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A close of several things (a function named close, release…, destroy, onDestroy, onCleared, dispose, stop…) never
 * writes its steps one after another: a step that threw left every later one held (the read-aloud service's session and
 * player after its wake lock or audio focus failed; a model's tensors after its session's close failed). Two or more
 * steps go through `closeEach` (or OwnedResources), or each sits in `runCatching`, `try` or `finally`. A job's
 * `cancel()` does not throw and is not counted.
 */
class CloseStepsArchitectureTest {
    private val closingFunction = Regex(
        """\bfun\s+(?:[\w.<>]+\.)?(close\w*|release\w*|destroy\w*|onDestroy|onCleared|dispose\w*|stop\w*|tearDown|shutdown\w*)\s*\("""
    )
    private val step = Regex(
        """\.(close|release|destroy|recycle|shutdown|shutdownNow|stop|disconnect)\(\s*\)|\bunregisterReceiver\(|\babandonAudioFocusRequest\(|\bunbindService\("""
    )
    /** Regions whose steps are already tried one by one. */
    private val guarded = Regex("""\b(closeEach|runCatching|try|finally|own)\s*[({]""")

    @Test fun everyCloseOfSeveralStepsTriesEachOne() {
        val files = ProductionCode.files
        assertTrue("the scope is the production code (${files.size} files)", files.size > 1000)
        val found = files.flatMap { file ->
            unguardedCloses(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("closes of several steps written one after another (use closeEach)", emptyList<String>(), found)
    }

    /** The rule finds the code it replaced, and not the guarded forms. */
    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = listOf(
            """
            private fun releaseResources() {
                wakeLock?.let { if (it.isHeld) it.release() }
                focus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
                mediaSession?.release()
                player?.release()
            }
            """,
            "override fun close() { local.close(); cloud.close() }",
            "fun close() { closed.value = true; assetTasks.cancel(); engines.value.toList().forEach { it.close() } }",
        )
        earlier.forEach { code -> assertEquals(code.trim(), 1, unguardedCloses(code).size) }
        val guardedForms = listOf(
            "override fun close() = closeEach({ local.close() }, { cloud.close() })",
            "fun close() { try { a.close() } finally { b.close() } }",
            "fun stop() { job?.cancel(); other.cancel(); engine?.stop() }",
        )
        guardedForms.forEach { code -> assertEquals(code, emptyList<String>(), unguardedCloses(code)) }
    }

    /** `name:line` of each closing function in [code] with two or more steps outside a guarded region. */
    private fun unguardedCloses(code: String): List<String> = closingFunction.findAll(code).mapNotNull { found ->
        val params = code.indexOf('(', found.range.first)
        var i = matching(code, params, '(', ')') + 1
        while (i < code.length && code[i] != '{' && code[i] != '=' && code[i] != '\n') i++
        if (i >= code.length) return@mapNotNull null
        val body = if (code[i] == '{') code.substring(i, matching(code, i, '{', '}') + 1)
            else code.substring(i, code.indexOf('\n', i).takeIf { it > 0 } ?: code.length)
        val bare = withoutGuarded(body)
        // A loop over many closes counts as two steps.
        val count = step.findAll(bare).count() + Regex("""forEach\s*\{[^}]*\.(close|release)\(\)""").findAll(bare).count()
        if (count < 2) return@mapNotNull null
        "${found.groupValues[1]}:${code.substring(0, found.range.first).count { it == '\n' } + 1}"
    }.toList()

    /** [body] with the arguments or blocks of guarded calls blanked. */
    private fun withoutGuarded(body: String): String {
        val text = StringBuilder(body)
        guarded.findAll(body).forEach { call ->
            val open = call.range.last
            val close = matching(body, open, body[open], if (body[open] == '(') ')' else '}')
            for (k in open..close) if (text[k] != '\n') text.setCharAt(k, ' ')
        }
        return text.toString()
    }

    private fun matching(code: String, open: Int, opening: Char, closing: Char): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                opening -> depth++
                closing -> if (--depth == 0) return i
            }
        }
        return code.length - 1
    }
}
