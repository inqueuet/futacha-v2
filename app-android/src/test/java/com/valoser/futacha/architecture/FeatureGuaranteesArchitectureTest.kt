package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/feature-guarantees.md lists, for every feature that posts a notification through AppNotifications, what it promises
 * and the tests that check it. A new file posting notifications fails here until it has a row; a row naming a test that
 * was renamed or removed fails too.
 */
class FeatureGuaranteesArchitectureTest {
    private fun file(path: String) = listOf(File(path), File("../$path")).first { it.isFile }
    private val root by lazy { file("CLAUDE.md").absoluteFile.parentFile }
    private val table by lazy { file("docs/feature-guarantees.md").readText() }

    private class Row(val files: Set<String>, val tests: Set<String>)

    private fun rowsOf(text: String): List<Row> = text.lines()
        .filter { it.startsWith("| ") && !it.startsWith("| 機能") }
        .map { line ->
            val cells = line.split('|').map { it.trim() }
            Row(
                files = Regex("""`([A-Za-z]+\.kt)`""").findAll(cells[2]).map { it.groupValues[1] }.toSet(),
                tests = Regex("""`([A-Z][A-Za-z]+Test)`""").findAll(cells[4]).map { it.groupValues[1] }.toSet(),
            )
        }

    private val usesTheNotificationPart = Regex("""\bAppNotifications\b""")

    @Test fun everyFileThatPostsNotificationsHasARow() {
        val posting = ProductionCode.files.filter {
            usesTheNotificationPart.containsMatchIn(AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(it.text))
        }.map { it.nameWithExtension }.toSet()
        assertTrue("found no file using AppNotifications", posting.size >= 5)
        val listed = rowsOf(table).flatMap { it.files }.toSet()
        assertEquals("files posting notifications with no row", emptySet<String>(), posting - listed)
    }

    @Test fun everyRowHasTestsThatExist() {
        val rows = rowsOf(table)
        assertTrue("the table has no rows", rows.size >= 5)
        assertTrue("a row with no test", rows.all { it.tests.isNotEmpty() })
        val existing = root.listFiles().orEmpty().filter { File(it, "src").isDirectory }
            .flatMap { module -> File(module, "src").walk().filter { it.extension == "kt" }.map { it.nameWithoutExtension }.toList() }
            .toSet()
        assertEquals("tests named in the table that do not exist", emptySet<String>(), rows.flatMap { it.tests }.toSet() - existing)
    }

    @Test fun theRuleFindsATableThatMissesAFileOrATest() {
        val earlier = "| 機能 | ファイル | 守る事 | 確かめる試験 |\n|---|---|---|---|\n| 保存 | `A.kt` | x | `ATest` |\n| 読み上げ | `B.kt` | y | なし |\n"
        val rows = rowsOf(earlier)
        assertEquals(setOf("A.kt", "B.kt"), rows.flatMap { it.files }.toSet())
        assertTrue(setOf("A.kt", "B.kt", "C.kt") - rows.flatMap { it.files }.toSet() == setOf("C.kt"))
        assertTrue(rows.any { it.tests.isEmpty() })
    }
}
