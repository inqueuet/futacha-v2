package com.valoser.futacha.shared.state.room

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P12-15 / R-5 (owner, 2026-12-06): `db-aside/` keeps its newest set-aside events, not every one for ever. */
class AsideGenerationsTest {
    private val base = Files.createTempDirectory("aside-generations").toFile()
    private val aside = File(base, "db-aside")

    @AfterTest fun clean() { base.deleteRecursively() }

    private fun names() = aside.list().orEmpty().sorted()

    private fun plant(vararg names: String) {
        aside.mkdirs()
        names.forEach { File(aside, it).writeText(it) }
    }

    /** A clock set back to an earlier set-aside's time: both sets stay whole (renameTo replaced the earlier one). */
    @Test fun aSecondSetAsideOfTheSameTimeKeepsTheFirstWhole() {
        val db = File(base, "classic_tabs_compat.db")
        db.writeText("first"); File(base, "classic_tabs_compat.db-wal").writeText("first wal")
        val first = setDatabaseFilesAside(db.path, aside, "500-")
        db.writeText("second")
        val second = setDatabaseFilesAside(db.path, aside, "500-")
        assertEquals("500-classic_tabs_compat.db", first.name)
        assertTrue(second.name != first.name && second.name.startsWith("500-"), second.name)
        assertEquals("first", first.readText())
        assertEquals("first wal", File(aside, "500-classic_tabs_compat.db-wal").readText())
        assertEquals("second", second.readText())
        assertEquals(500L, asideGenerationOf(second.name), "the second set belongs to the same event")
    }

    @Test fun eachNameBelongsToTheEventOfItsStamp() {
        assertEquals(100L, asideGenerationOf("100-classic_tabs_compat.db-journal"))
        assertEquals(200L, asideGenerationOf("classic_tabs_compat.db-before-restore-200-wal"))
        assertEquals(300L, asideGenerationOf("files_history_store_manifest.json-before-restore-300"))
        assertNull(asideGenerationOf("notes.txt"))
    }

    @Test fun theNewestThreeEventsAndTheirJournalsAreKeptAndOlderOnesGo() {
        plant(
            "100-classic_tabs_compat.db", "100-classic_tabs_compat.db-journal",
            "classic_tabs_compat.db-before-restore-200", "x.json-before-restore-200",
            "300-classic_tabs_compat.db",
            "400-classic_tabs_compat.db", "400-classic_tabs_compat.db-wal",
            "notes.txt",
        )
        pruneAsideGenerations(aside, keep = 400L)
        assertEquals(
            listOf(
                "300-classic_tabs_compat.db", "400-classic_tabs_compat.db", "400-classic_tabs_compat.db-wal",
                "classic_tabs_compat.db-before-restore-200", "notes.txt", "x.json-before-restore-200",
            ),
            names(),
        )
    }

    @Test fun theOneJustSetAsideIsKeptAfterTheClockWasSetBack() {
        plant("500-a.db", "600-a.db", "700-a.db")
        pruneAsideGenerations(aside, keep = 50L)
        plant("50-a.db")
        pruneAsideGenerations(aside, keep = 50L)
        assertEquals(listOf("50-a.db", "500-a.db", "600-a.db", "700-a.db"), names())
    }

    @Test fun settingAFileAsideDropsTheOldestEvent() {
        plant("1-a.db", "2-a.db", "3-a.db")
        val database = File(base, "a.db").apply { writeText("current") }
        File(base, "a.db-journal").writeText("journal")
        val main = setDatabaseFilesAside(database.path, aside, "4-")
        assertEquals("4-a.db", main.name)
        assertEquals(listOf("2-a.db", "3-a.db", "4-a.db", "4-a.db-journal"), names())
        assertTrue(!database.exists())
    }
}
