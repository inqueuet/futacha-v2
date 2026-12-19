package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every numbered rule of CLAUDE.md has one row in docs/claude-md-rule-checks.md, which says what finds a breach of it,
 * and every test the table names exists. A rule added to CLAUDE.md without a row, or a row naming a test that was
 * renamed or removed, fails here.
 */
class RuleCheckTableArchitectureTest {
    private fun file(path: String) = listOf(File(path), File("../$path")).first { it.isFile }
    private val root by lazy { file("CLAUDE.md").absoluteFile.parentFile }

    /** "section-item" for each numbered rule of the Japanese part (the `##` sections, in order). */
    private fun rulesOf(claudeMd: String): List<String> {
        val japanese = claudeMd.substringBefore("\n# Basic principle (English)")
        return japanese.split("\n## ").drop(1).flatMapIndexed { index, section ->
            Regex("""^(\d+)\. """, RegexOption.MULTILINE).findAll(section).map { "${index + 1}-${it.groupValues[1]}" }.toList()
        }
    }

    private fun rowsOf(table: String): List<String> =
        Regex("""^\| (\d+-\d+) \|""", RegexOption.MULTILINE).findAll(table).map { it.groupValues[1] }.toList()

    private fun testsNamedIn(table: String): Set<String> =
        Regex("""`([A-Z][A-Za-z]+Test)`""").findAll(table).map { it.groupValues[1] }.toSet()

    @Test fun everyRuleHasOneRowAndEveryRowARule() {
        val rules = rulesOf(file("CLAUDE.md").readText())
        val rows = rowsOf(file("docs/claude-md-rule-checks.md").readText())
        assertTrue("CLAUDE.md read no rules", rules.size > 40)
        assertEquals("rows not in CLAUDE.md order, missing or repeated", rules, rows)
    }

    @Test fun everyTestTheTableNamesExists() {
        val named = testsNamedIn(file("docs/claude-md-rule-checks.md").readText())
        val existing = root.listFiles().orEmpty().filter { File(it, "src").isDirectory }
            .flatMap { module -> File(module, "src").walk().filter { it.extension == "kt" }.map { it.nameWithoutExtension }.toList() }
            .toSet()
        assertTrue("the table names no tests", named.size > 20)
        assertEquals("tests named in the table that do not exist", emptySet<String>(), named - existing)
    }

    /** Each row's last column says what its checks do not see (the next rules to add come from there). */
    @Test fun everyRowSaysWhatItsChecksDoNotSee() {
        val rows = file("docs/claude-md-rule-checks.md").readText().lines().filter { Regex("""^\| \d+-\d+ \|""").containsMatchIn(it) }
        val withoutIt = rows.filter { row -> row.trim().removeSurrounding("|").split(" | ").let { it.size != 5 || it.last().isBlank() } }
        assertTrue("the table has rows", rows.size > 40)
        assertEquals("rows without the column of what is not checked", emptyList<String>(), withoutIt.map { it.take(12) })
    }

    @Test fun theRuleFindsATableThatMissesARuleOrNamesAGoneTest() {
        val claudeMd = "# 開発\n\n## A\n\n1. **x**\n2. **y**\n\n## B\n\n1. **z**\n\n# Basic principle (English)\n\n1. not counted\n"
        assertEquals(listOf("1-1", "1-2", "2-1"), rulesOf(claudeMd))
        val missingOne = "| 番号 |\n|---|\n| 1-1 | x |\n| 2-1 | z |\n"
        assertTrue(rulesOf(claudeMd) != rowsOf(missingOne))
        assertEquals(setOf("NoSuchTest"), testsNamedIn("| 1-1 | x | 試験 | `NoSuchTest` |"))
    }
}
