package com.valoser.futacha.shared.state.room.history

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatOpenedDatabase
import com.valoser.futacha.shared.state.room.compat.FutachaDatabaseHistoryTables
import java.io.File
import java.util.concurrent.Executors

/**
 * 12-S3 tests: a compatibility database of its own, opened as the app opens one (today's helper makes 14, 14 -> 15
 * with the history tables, Room opens it), and its history tables. Robolectric only.
 */
internal class HistoryTestDatabase(val name: String) : AutoCloseable {
    val context: Context = ApplicationProvider.getApplicationContext()
    private val preRoom = File(context.noBackupFilesDir, "pre-room-$name")
    private val aside = File(context.noBackupFilesDir, "db-aside-$name")
    var opened: CompatOpenedDatabase.OnRoom = open(fresh = true)
        private set
    val tables: FutachaDatabaseHistoryTables get() = FutachaDatabaseHistoryTables(opened.database)

    private fun open(fresh: Boolean): CompatOpenedDatabase.OnRoom {
        if (fresh) {
            context.deleteDatabase(name)
            preRoom.deleteRecursively()
            aside.deleteRecursively()
        }
        return offMain {
            CompatDatabaseOpener(context, name, numberFile = null, preRoomDirectory = preRoom, asideDirectory = aside, usableSpace = { _, _ -> Long.MAX_VALUE })
                .open() as CompatOpenedDatabase.OnRoom
        }
    }

    /** Closes Room and opens the same file again (a new process). */
    fun reopen() {
        opened.close()
        opened = open(fresh = false)
    }

    override fun close() {
        runCatching { opened.close() }
        context.deleteDatabase(name)
    }

    companion object {
        fun <T> offMain(block: () -> T): T = Executors.newSingleThreadExecutor().let { pool ->
            try {
                pool.submit<T> { block() }.get()
            } catch (e: java.util.concurrent.ExecutionException) {
                throw e.cause!!
            } finally {
                pool.shutdown()
            }
        }
    }
}
