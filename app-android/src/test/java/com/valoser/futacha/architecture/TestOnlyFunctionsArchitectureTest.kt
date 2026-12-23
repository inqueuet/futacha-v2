package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A test checks the function the app calls. The app had moved to another function while the tests went on with the one it
 * left behind (the pictures hidden by a likeness, a mix's missing times, the row of a history): they passed whatever the
 * app did. So a function of the app that only tests name fails, unless quality/functions-only-tests-call.tsv has it:
 *
 * - `generated`: generated code calls it,
 * - `hook`: made for the tests, to look at or prepare the live code (its detail says what),
 * - `front`: a shorter way into the live function its detail names; the rule checks that it goes there,
 * - `unused`: left behind. Its tests promise nothing about the app; none is added, and a removed one leaves the list.
 *
 * A name ending in `ForTest` or `ForMeasure` says it already.
 */
class TestOnlyFunctionsArchitectureTest {
    private data class Row(val function: String, val kind: String, val detail: String)

    private val word = Regex("""\w+""")
    private val declaration = Regex("""(?m)^([^\n]*?)\bfun\s+(?:<[^>\n]*>\s*)?(?:[\w<>?.*, ]+\.)?(\w+)\s*\(""")

    private fun count(files: Map<String, String>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        files.values.forEach { text -> word.findAll(TestCode.code(text)).forEach { counts.merge(it.value, 1, Int::plus) } }
        return counts
    }

    /** `File.kt#function` for each function named in [app] only where it is declared, and in [tests]. */
    private fun onlyTestsCall(app: Map<String, String>, counts: Map<String, Int>, tests: Map<String, String>): Set<String> {
        val inTests = tests.filterKeys { "/architecture/" !in it }.values.flatMapTo(HashSet()) { text -> word.findAll(TestCode.code(text)).map { it.value }.toList() }
        return app.flatMap { (path, text) ->
            declaration.findAll(TestCode.code(text)).filter { "override" !in it.groupValues[1] }.map { it.groupValues[2] }
                .filter { counts[it] == 1 && it in inTests && !it.endsWith("ForTest") && !it.endsWith("ForMeasure") }
                .map { "${path.substringAfterLast('/')}#$it" }.toList()
        }.toSet()
    }

    private fun rows(): List<Row> = File(TestCode.root, "quality/functions-only-tests-call.tsv").readLines().drop(1).filter { it.isNotBlank() }
        .map { line -> line.split('\t').let { Row("${it[0]}#${it[1]}", it[2], it[3]) } }

    private val app by lazy { ProductionCode.files.associate { it.path to it.text } }
    private val counts by lazy { count(app) }

    @Test fun testsCallTheFunctionsTheAppCalls() {
        assertTrue("no code read", app.size > 500 && TestCode.files.size > 500)
        val listed = rows()
        assertEquals("one row each", listed.size, listed.map { it.function }.toSet().size)
        assertEquals(
            "functions only tests call, and the list of them (test the function the app calls, and remove this one)",
            listed.map { it.function }.toSortedSet(), onlyTestsCall(app, counts, TestCode.files).toSortedSet()
        )
    }

    @Test fun eachListedFunctionIsWhatItsRowSays() {
        val wrong = rows().filterNot { row ->
            when (row.kind) {
                "generated", "hook" -> row.detail.length > 5
                "unused" -> true
                "front" -> {
                    val (file, function) = row.function.split('#')
                    val body = app.filterKeys { it.endsWith("/$file") }.values.flatMap(TestCode::functions).first { it.name == function }.body
                    // Named by its declaration, by this one, and by the app's own way.
                    Regex("""\b\Q${row.detail}\E\b""").containsMatchIn(body) && (counts[row.detail] ?: 0) > 2
                }
                else -> false
            }
        }
        assertEquals(emptyList<Row>(), wrong)
    }

    @Test fun theRuleFindsAFunctionTheAppLeftBehind() {
        val app = mapOf(
            "a/Hash.kt" to "internal fun hiddenPosts(x: Int) = old(x)\nfun old(x: Int) = x // hiddenPosts\nfun live() = Unit\nfun lookForTest() = 1",
            "a/Screen.kt" to "fun Screen() { live(); println(\"hiddenPosts\") }",
        )
        val tests = mapOf("t/HashTest.kt" to "@Test fun a() { hiddenPosts(1); live(); lookForTest() }")
        assertEquals(setOf("Hash.kt#hiddenPosts"), onlyTestsCall(app, count(app), tests))
    }
}
