package com.valoser.futacha.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import com.valoser.futacha.shared.state.classicstore.ClassicSchemaColumn
import com.valoser.futacha.shared.state.classicstore.classicColumnHasUsableDefault
import com.valoser.futacha.shared.state.classicstore.classicDowngradeIncompatibilities
import com.valoser.futacha.shared.state.classicstore.setAsideIncompatibleCompatibilityDatabase

class CompatibilityDatabaseDowngradeTest {
    private fun column(name: String, notNull: Boolean = true, hasDefault: Boolean = false, primaryKey: Boolean = false) =
        ClassicSchemaColumn(name, notNull, hasDefault, primaryKey)

    private val expected = mapOf(
        "compat_tab" to listOf(column("tab_key", primaryKey = true), column("title")),
        "compat_metadata" to listOf(column("key", primaryKey = true), column("value"))
    )

    @Test
    fun additiveNewerSchemaIsAccepted() {
        val actual = mapOf(
            "compat_tab" to listOf(
                column("tab_key", primaryKey = true),
                column("title"),
                column("future_flag", hasDefault = true),
                column("future_note", notNull = false)
            ),
            "COMPAT_METADATA" to listOf(column("KEY", primaryKey = true), column("value")),
            "compat_future_table" to listOf(column("id", primaryKey = true), column("required"))
        )
        assertEquals(emptyList<String>(), classicDowngradeIncompatibilities(expected, actual))
    }

    @Test
    fun removedTablesOrColumnsAndRequiredNewColumnsAreRejected() {
        val actual = mapOf(
            "compat_tab" to listOf(column("tab_key", primaryKey = true), column("required_without_default"))
        )
        val reasons = classicDowngradeIncompatibilities(expected, actual)
        assertTrue(reasons.toString(), "missing column compat_tab.title" in reasons)
        assertTrue(reasons.toString(), "required column compat_tab.required_without_default" in reasons)
        assertTrue(reasons.toString(), "missing table compat_metadata" in reasons)
    }

    @Test
    fun theDatabaseAndItsJournalsAreSetAsideTogether() {
        val dir = Files.createTempDirectory("compat-db").toFile()
        try {
            val db = File(dir, "compat.db").apply { writeText("db") }
            File(dir, "compat.db-wal").writeText("wal")
            val target = setAsideIncompatibleCompatibilityDatabase(db, 9, 1L)
            assertFalse(db.exists()); assertFalse(File(dir, "compat.db-wal").exists())
            assertEquals("db", target.readText())
            assertEquals("wal", File(target.path + "-wal").readText())
        } finally { dir.deleteRecursively() }
    }

    // Audit 32: when one file could not be moved, the others stayed moved: a fresh database could open beside the
    // old WAL, or the old database lost its journal.
    @Test
    fun aFileThatCannotBeMovedLeavesEveryFileWhereItWas() {
        val dir = Files.createTempDirectory("compat-db").toFile()
        try {
            val db = File(dir, "compat.db").apply { writeText("db") }
            val wal = File(dir, "compat.db-wal").apply { writeText("wal") }
            val shm = File(dir, "compat.db-shm").apply { writeText("shm") }
            // Something already in the way of the moved -shm.
            File(dir, "compat.db.newer-v9-1-shm").apply { mkdirs(); File(this, "x").writeText("x") }

            assertThrows(IllegalStateException::class.java) { setAsideIncompatibleCompatibilityDatabase(db, 9, 1L) }

            assertEquals("db", db.readText())
            assertEquals("wal", wal.readText())
            assertEquals("shm", shm.readText())
            assertFalse(File(dir, "compat.db.newer-v9-1").exists())
            assertFalse(File(dir, "compat.db.newer-v9-1-wal").exists())
        } finally { dir.deleteRecursively() }
    }

    // Audit 33: a newer NOT NULL column declared DEFAULT NULL counted as having a default, so this build's inserts,
    // which leave it out, failed on its constraint.
    @Test
    fun aDefaultOfNullIsNoDefault() {
        assertFalse(classicColumnHasUsableDefault(null))
        assertFalse(classicColumnHasUsableDefault("NULL"))
        assertFalse(classicColumnHasUsableDefault("null"))
        assertFalse(classicColumnHasUsableDefault(" (NULL) "))
        assertTrue(classicColumnHasUsableDefault("0"))
        assertTrue(classicColumnHasUsableDefault("''"))
        assertTrue(classicColumnHasUsableDefault("'NULL'"))
        assertTrue(classicColumnHasUsableDefault("CURRENT_TIMESTAMP"))
    }

    // Audit 34: a column this build writes as nullable, or leaves to its default, that a newer build made NOT NULL
    // without a default was accepted, and this build's inserts then failed.
    @Test
    fun aKnownColumnMadeStricterIsRejected() {
        val mine = mapOf("compat_tab" to listOf(
            column("tab_key", primaryKey = true), column("note", notNull = false), column("count", hasDefault = true), column("title"),
        ))
        val newer = mapOf("compat_tab" to listOf(
            column("tab_key", primaryKey = true), column("note"), column("count"), column("title"),
        ))
        assertEquals(
            listOf("stricter column compat_tab.note", "stricter column compat_tab.count"),
            classicDowngradeIncompatibilities(mine, newer)
        )
        // The same constraint as this build's, or a looser one, is still accepted.
        val looser = mapOf("compat_tab" to listOf(
            column("tab_key", primaryKey = true), column("note", notNull = false), column("count", hasDefault = true),
            column("title", notNull = false),
        ))
        assertEquals(emptyList<String>(), classicDowngradeIncompatibilities(mine, looser))
    }
}
