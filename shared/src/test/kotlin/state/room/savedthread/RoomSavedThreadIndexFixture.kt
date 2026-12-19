package com.valoser.futacha.shared.state.room.savedthread

import com.valoser.futacha.shared.repository.SavedThreadIndexChooser
import com.valoser.futacha.shared.repository.SavedThreadIndexRouting
import com.valoser.futacha.shared.state.room.compat.FutachaDatabaseSavedThreadTables
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 12-S2 (design part 2, 4-6): the auto-save index tables under the repository cases written for index.json. While
 * [install]ed, every SavedThreadRepository a test makes on a base directory other than a SaveLocation keeps its index
 * in tables of a database of its own for that base directory (one fresh file per base per test), as the app's
 * auto-save repository does once its database opened. Each base's first use imports what index.json holds then, as
 * the app's first start at 15 does; index.json is not moved aside (the mark alone makes it unread, as in the app).
 * Repositories made again on the same base (a restarted process) get the same tables. Robolectric only.
 */
internal class RoomSavedThreadIndexFixture(private val prefix: String) : AutoCloseable {
    private class Entry(val database: HistoryTestDatabase, val index: RoomSavedThreadIndex)

    private val mutex = Mutex()
    private val entries = LinkedHashMap<String, Entry>()

    /** The tables of [baseDirectory], once a repository on it was used. */
    fun tablesOf(baseDirectory: String): SavedThreadTablesAccess? = entries[baseDirectory]?.index?.tables

    fun install() {
        SavedThreadIndexRouting.overrideForTest = { _, baseDirectory, useSaveLocationApi ->
            if (useSaveLocationApi) null else SavedThreadIndexChooser { repository -> choose(baseDirectory, repository) }
        }
    }

    /** Repositories made in [block] keep their index.json (a store to compare the tables with). */
    fun <T> onIndexJson(block: () -> T): T {
        val installed = SavedThreadIndexRouting.overrideForTest
        SavedThreadIndexRouting.overrideForTest = null
        try {
            return block()
        } finally {
            SavedThreadIndexRouting.overrideForTest = installed
        }
    }

    private suspend fun choose(baseDirectory: String, repository: com.valoser.futacha.shared.repository.SavedThreadRepository): RoomSavedThreadIndex =
        mutex.withLock {
            entries[baseDirectory]?.let { return@withLock it.index }
            val database = HistoryTestDatabase("$prefix-${entries.size}.db")
            val tables = FutachaDatabaseSavedThreadTables(database.opened.database)
            val outcome = SavedThreadIndexImporter(tables, repository, mover = object : com.valoser.futacha.shared.state.room.history.HistorySourceMover { override suspend fun moveAside(creationNumber: String) = Unit }).run()
            check(outcome.onTables) { "the test index was not imported: $outcome" }
            RoomSavedThreadIndex(tables).also { entries[baseDirectory] = Entry(database, it) }
        }

    /** Closes the databases; fails when no repository of the test used the tables (the case ran on index.json). */
    override fun close() {
        SavedThreadIndexRouting.overrideForTest = null
        val used = entries.isNotEmpty()
        entries.values.forEach { it.database.close() }
        entries.clear()
        check(used) { "no repository of this test kept its index in the tables" }
    }
}
