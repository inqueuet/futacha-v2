package com.valoser.futacha.shared.state.room.history

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 3-1, version 3): a Room write whose parameter is HistoryEntryEntity writes the
 * whole row, compat_* included, so it would wipe としあき(仮)'s values. Only insertEntries takes one, and only the 12-S3
 * import (into an empty table) calls it.
 */
class HistoryDaoWritesTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val main = File(root, "shared/src/main/kotlin")

    @Test fun onlyInsertEntriesTakesWholeRows() {
        val dao = File(main, "state/room/history/HistoryDao.kt").readText()
        val takingRows = Regex("""fun\s+(\w+)\s*\(([^)]*)\)""").findAll(dao)
            .filter { Regex("""\bHistoryEntryEntity\b""").containsMatchIn(it.groupValues[2]) }
            .map { it.groupValues[1] }.toList()
        assertEquals(listOf("insertEntries"), takingRows)
    }

    @Test fun onlyTheImportCallsInsertEntries() {
        val callers = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""\.insertEntries\s*\(""").containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertEquals(listOf("HistorySourceImporter.kt"), callers)
        val importer = File(main, "state/room/history/HistorySourceImporter.kt").readText()
        assertTrue(importer.indexOf("compatEntryCount()") in 0 until importer.indexOf("deleteAllEntries()"), "the import checks for としあき(仮)'s rows first")
    }
}
