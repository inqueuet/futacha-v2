package com.valoser.futacha.lint

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * In a `when` of the Lint rules, an `is` branch for a type placed after a branch for one of its supertypes never runs:
 * a walk up the code stopped at every lambda because `is KtDeclarationWithBody` came before `is KtFunctionLiteral` (a
 * lambda is a declaration with a body too), and the dropped-answer check missed a catch around `withContext { }`. Each
 * `when` here is checked against the real classes: no type may follow one of its supertypes.
 */
class WhenBranchOrderTest {
    private val sources = File("src/main/kotlin/com/valoser/futacha/lint")

    @Test fun noBranchOfAWhenFollowsOneForItsSupertype() {
        val files = sources.listFiles().orEmpty().filter { it.extension == "kt" }
        assertTrue("no Lint sources found", files.isNotEmpty())
        val checked = files.sumOf { whens(it.readText()).size }
        assertTrue("no when with two typed branches found: the check checks nothing", checked > 0)
        assertEquals(emptyList<String>(), files.flatMap { unreachable(it.name, it.readText()) })
    }

    @Test fun theRuleFindsTheEarlierWalk() {
        val earlier = """
            import org.jetbrains.kotlin.psi.KtDeclarationWithBody
            import org.jetbrains.kotlin.psi.KtFunctionLiteral
            fun f(parent: Any) {
                when (parent) {
                    is KtDeclarationWithBody -> return
                    is KtFunctionLiteral -> {
                        println()
                    }
                }
            }
        """.trimIndent()
        assertEquals(listOf("Walk.kt:6: KtFunctionLiteral after KtDeclarationWithBody"), unreachable("Walk.kt", earlier))
        val fixed = earlier.lines().let { it.take(4) + it[5] + it[6] + it[7] + it[4] + it.drop(8) }.joinToString("\n")
        assertTrue(fixed, unreachable("Walk.kt", fixed).isEmpty())
    }

    private fun unreachable(name: String, text: String): List<String> {
        val imports = Regex("""^import\s+([\w.]+)\.(\w+)\s*$""", RegexOption.MULTILINE).findAll(text)
            .associate { it.groupValues[2] to "${it.groupValues[1]}.${it.groupValues[2]}" }
        val wildcards = Regex("""^import\s+([\w.]+)\.\*\s*$""", RegexOption.MULTILINE).findAll(text).map { it.groupValues[1] }.toList()
        fun classOf(simple: String): Class<*>? = (listOfNotNull(imports[simple]) + wildcards.map { "$it.$simple" })
            .firstNotNullOfOrNull { runCatching { Class.forName(it, false, javaClass.classLoader) }.getOrNull() }
        val unreachable = mutableListOf<String>()
        for (branches in whens(text)) {
            for ((i, later) in branches.withIndex()) for (earlierBranch in branches.take(i)) {
                val (laterName, line) = later
                val earlierName = earlierBranch.first
                val laterClass = classOf(laterName) ?: continue
                val earlier = classOf(earlierName) ?: continue
                val at = "$name:$line"
                if (earlier.isAssignableFrom(laterClass) && earlier != laterClass) unreachable += "$at: $laterName after $earlierName"
            }
        }
        return unreachable
    }

    /** Each `when { }`'s typed branches at its own level, in order: (type name, line). */
    private fun whens(text: String): List<List<Pair<String, Int>>> = Regex("""\bwhen\s*(\([^)]*\))?\s*\{""").findAll(text).map { m ->
        val open = m.range.last
        var depth = 0
        var at = open
        val branches = mutableListOf<Pair<String, Int>>()
        var lineStart = true
        while (at < text.length) {
            val c = text[at]
            when (c) {
                '{', '(' -> depth++
                '}', ')' -> { depth--; if (depth == 0) break }
                '\n' -> lineStart = true
            }
            if (depth == 1 && lineStart && c != '\n' && !c.isWhitespace()) {
                lineStart = false
                val head = text.substring(at).substringBefore("->").substringBefore('\n')
                Regex("""(?:^|,)\s*is\s+(\w+)""").findAll(head).forEach { branch ->
                    branches += branch.groupValues[1] to (text.substring(0, at).count { it == '\n' } + 1)
                }
            } else if (c != '\n' && !c.isWhitespace()) lineStart = false
            at++
        }
        branches
    }.filter { it.size >= 2 }.toList()
}
