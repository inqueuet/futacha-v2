package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A test that starts the modes' synchronization in the background stops it by a time or a poll, so whether its last pass
 * reads the store once more changes from run to run. The statement log of such a test is in the list of logs that depend
 * on timing and never among the pinned ones: eight tests pinned beside it were equal in every run for weeks, and then
 * one read the store six statements longer and stopped a whole gate that had nothing to do with it.
 */
class SyncLogTimingArchitectureTest {
    private val starts = setOf("bridgeProfileBoardsAndHistory", "synchronizeSharedHistory")

    /** "Class#method" of each test that runs a synchronization, itself or through functions of its file, subclasses too. */
    private fun testsThatSync(files: Collection<String>): Set<String> {
        val declared = files.flatMap { text ->
            Regex("""\bclass\s+(\w+)(?:\s*\([^)]*\))?(?:\s*:\s*(\w+)\s*\()?""").findAll(TestCode.code(text))
                .map { it.groupValues[1] to it.groupValues[2] }.toList()
        }
        return files.filter { text -> starts.any { it in text } }.flatMap { text ->
            val functions = TestCode.functions(text)
            val syncing = starts.toMutableSet()
            do {
                val more = functions.filter { it.name !in syncing && it.calls(syncing) }.map { it.name }
                syncing += more
            } while (more.isNotEmpty())
            val here = Regex("""\bclass\s+(\w+)""").findAll(TestCode.code(text)).map { it.groupValues[1] }.toMutableSet()
            here += declared.filter { it.second in here }.map { it.first }
            functions.filter { it.isTest && it.name in syncing }.flatMap { test -> here.map { "$it#${test.name}" } }
        }.toSet()
    }

    private fun TestFunction.calls(names: Set<String>): Boolean {
        val inside = body.substring(body.indexOf(name) + name.length)
        return Regex("""\b(\w+)\s*[({]""").findAll(inside).any { it.groupValues[1] in names }
    }

    /** "Class#method" of each log a table names; [column] is where the name stands. */
    private fun logsOf(table: String, column: Int): Set<String> = table.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        .map { it.split('\t')[column].substringBeforeLast('#').substringAfterLast('.') }.toSet()

    private fun table(path: String): String? = File(TestCode.root, path).takeIf { it.isFile }?.readText()

    @Test fun noLogOfATestThatSyncsIsPinned() {
        val syncing = testsThatSync(TestCode.files.values)
        assertTrue("tests that run a synchronization: $syncing", syncing.size > 40)
        // The public source has no records.
        val pinned = logsOf(table("quality/compat-sql-log/a.tsv") ?: return, 2)
        val timing = logsOf(table("quality/compat-sql-log/timing-dependent.tsv") ?: return, 0)
        assertTrue("the pinned logs were read", pinned.size > 100)
        assertTrue("the tests found are the ones of the list", (syncing intersect timing).size > 40)
        assertEquals(
            "logs that change with the background synchronization: move them from a.tsv to timing-dependent.tsv",
            emptySet<String>(), syncing intersect pinned,
        )
    }

    @Test fun theRuleFindsASyncBehindHelpersNestedFunctionsAndSubclasses() {
        val base = """
            open class SyncTest {
                @Test fun direct() = runBlocking { launch { bridgeProfileBoardsAndHistory(state, compat, true) } }
                @Test fun behindAHelper() = withStores { settle() }
                @Test fun nested() = withStores { fun sync() = launch { synchronizeSharedHistory(state, compat) }; sync() }
                @Test fun onlyReads() = withStores { read() }
                private fun settle() { runSync { true } }
                private fun runSync(done: () -> Boolean) { bridgeProfileBoardsAndHistory(state, compat, true) }
                private fun read() = 1
            }
        """.trimIndent()
        val room = "class SyncRoomTest : SyncTest() { }"
        assertEquals(
            listOf("SyncTest", "SyncRoomTest").flatMap { name -> listOf("direct", "behindAHelper", "nested").map { "$name#$it" } }.toSet(),
            testsThatSync(listOf(base, room)),
        )
        assertEquals(setOf("SyncTest#direct"), logsOf("# head\nabc\t12\tcom.valoser.SyncTest#direct#1.log\n", 2))
    }
}
