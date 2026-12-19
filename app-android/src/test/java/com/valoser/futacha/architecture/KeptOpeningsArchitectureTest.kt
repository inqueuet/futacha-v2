package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What is opened (a stream, a file handle, a descriptor) is never the value of a wait's block unless it is kept
 * (`keepOpened` and `keep`): `withContext`, `runInterruptible`, `withTimeout` and a scope drop their block's value when
 * their coroutine is cancelled or times out just as the block returns, and nothing closed the stream then (the saved
 * original's reader, the outside app's documents opened for a read or a save, a saved original's descriptor). The SAF
 * provider call is not a wait of this kind: its own limit and its close of a late answer replaced the `withTimeout`.
 *
 * What it sees: calls named `open…(` and the JDK's stream constructors and `.inputStream()`/`.outputStream()`, as the
 * value of the block (followed only by `?: error`/`?: throw` and the block's end; of an `if`, the last branch is seen). A function opening under
 * another name is not seen; such a function keeps what it opens itself.
 */
class KeptOpeningsArchitectureTest {
    private val waits = Regex("""\b(withTimeout|withTimeoutOrNull|withContext|runInterruptible|coroutineScope|supervisorScope)\b""")
    private val opens = Regex(
        """(\bopen[A-Z]\w*|\.inputStream|\.outputStream|\bFileInputStream|\bFileOutputStream|\bRandomAccessFile)\s*\("""
    )

    /** Opens whose value leaves a wait on purpose, each with why. */
    private val allowed = mapOf(
        // A tab of an MHT is opened, not a stream.
        "FutaberMhtLibrary.kt:openBytes" to "opens a tab, nothing to close",
    )

    @Test fun nothingOpenedIsTheValueOfAWaitUnlessKept() {
        val files = ProductionCode.files
        assertTrue("the scope is the production code (${files.size} files)", files.size > 1000)
        val found = files.flatMap { file ->
            droppedOpens(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:$it" }
        }.filter { it.substringBeforeLast(':') !in allowed }
        assertEquals("opened as a wait's value without keepOpened", emptyList<String>(), found)
    }

    @Test fun everyAllowedOpenIsStillThere() {
        val seen = ProductionCode.files.flatMap { file ->
            droppedOpens(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:${it.substringBeforeLast(':')}" }
        }.toSet()
        assertEquals(allowed.keys, allowed.keys.filter { it in seen }.toSet())
    }

    /** The rule finds the code it replaced, and not the kept forms. */
    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = listOf(
            "val handle = withContext(dispatcher) { fileSystem.openReadOnly(file) }",
            """
            val input = runInterruptible {
                if (path.startsWith("content://")) context.contentResolver.openInputStream(path.toUri())
                else File(resolveAbsolutePath(path)).inputStream()
            } ?: error("x")
            """,
            "return runInterruptible { context.contentResolver.openOutputStream(file.uri, mode) }",
            "val descriptor = runInterruptible { openAsset(resolver, url.toUri()) }",
            "val output = withTimeout(10) { openTreeFileForWrite(baseDir, relativePath, mode) }",
        )
        earlier.forEach { code -> assertTrue(code.trim(), droppedOpens(code).isNotEmpty()) }
        val kept = listOf(
            "keepOpened<FileHandle>(close) { withContext(dispatcher) { keep(fileSystem.openReadOnly(file)) } }",
            "keepOpened<OutputStream>(close) { runInterruptible { resolver.openOutputStream(uri, mode)?.let(::keep) } }",
            "withContext(io) { file.inputStream().use { it.readBytes() } }",
            "withContext(io) { val out = openTreeFileForWrite(a, b, c)\n write(out) }",
        )
        kept.forEach { code -> assertEquals(code, emptyList<String>(), droppedOpens(code)) }
    }

    /** `name:line` of each open in [code] that is the value of a wait's block and not kept. */
    private fun droppedOpens(code: String): List<String> = waits.findAll(code).flatMap { call ->
        val open = blockAfter(code, call.range.last + 1) ?: return@flatMap emptySequence()
        val close = matching(code, open, '{', '}')
        opens.findAll(code.substring(open, close)).mapNotNull { found ->
            val start = open + found.range.first
            val end = matching(code, open + found.range.last, '(', ')')
            val before = code.substring(maxOf(open, start - 6), start)
            if (before.endsWith("keep(")) return@mapNotNull null
            if (!isTheValue(code.substring(end + 1, close))) return@mapNotNull null
            "${found.groupValues[1].trimStart('.')}:${code.substring(0, start).count { it == '\n' } + 1}"
        }
    }.distinct().toList()

    /** The rest of the wait's block after an open's call: nothing, or only a check for null; never a `keep`. */
    private fun isTheValue(rest: String): Boolean {
        var tail = rest.trimStart()
        if (tail.startsWith("?:")) tail = tail.substringAfter('\n', "").trimStart()
        return tail.isEmpty()
    }

    /** The `{` of the block the call at [from] takes: `name {`, or `name(arguments) {` on the same line; null otherwise. */
    private fun blockAfter(code: String, from: Int): Int? {
        var i = from
        fun skipSpaces() { while (i < code.length && (code[i] == ' ' || code[i] == '\t')) i++ }
        skipSpaces()
        if (i < code.length && code[i] == '(') {
            i = matching(code, i, '(', ')') + 1
            skipSpaces()
        }
        return i.takeIf { it < code.length && code[it] == '{' }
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
