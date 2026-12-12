package com.valoser.futacha.shared.network

import kotlin.test.assertEquals

/**
 * The values io.ktor 3.6.2 gave, recorded in resources/network/ktor-3.6.2-goldens (one line per check, in order:
 * input TAB value) while KtorParityTest still compared against Ktor (10-9). 11-D1b/c: the copy of ktor-http is gone and
 * the own code in network/url, network/cookie and network/http is checked against the same lines. A line that pinned
 * only a deleted class or function is passed over with [skip], by its input, so the order is still checked.
 */
class KtorGoldens(private val file: String) {
    private val queue = ArrayDeque(
        requireNotNull(javaClass.getResourceAsStream("/network/ktor-3.6.2-goldens/$file.txt")) { file }.bufferedReader().readText()
            .lineSequence().filter { it.isNotEmpty() }.map { line -> val (i, v) = line.split('\t', limit = 2); unesc(i) to unesc(v) }.toList(),
    )

    /** The next line's recorded value for [input]. */
    fun next(input: Any?): String {
        val (expectedInput, expected) = queue.removeFirst()
        assertEquals(expectedInput, input.toString(), "golden order in $file")
        return expected
    }

    /** [ours] as text (or `throws` and the exception's simple name) equals the next line's value. */
    inline fun same(input: Any?, ours: () -> Any?) {
        val o = runCatching(ours).fold({ it.toString() }, { "throws ${it::class.simpleName}" })
        assertEquals(next(input), o, "input: $input")
    }

    fun skip(input: Any?) {
        next(input)
    }

    fun assertAllRead() = assertEquals(emptyList(), queue.toList(), "lines not checked in $file")

    private fun unesc(v: String) = buildString {
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                append(when (v[i + 1]) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; else -> v[i + 1] }); i += 2
            } else { append(c); i++ }
        }
    }
}
