package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.state.room.MigrationStamp
import com.valoser.futacha.shared.state.room.history.HistoryDao
import com.valoser.futacha.shared.state.room.history.HistoryTablesAccess

/**
 * 12-S3: the history tables on [database] (classic_tabs_compat.db at 15). Transactions run on Room's connection - the
 * one the compatibility store writes through too - but outside the store's Mutex (design 1-7): under TRUNCATE there is
 * one connection, so a long transaction of either side makes the other wait.
 */
internal class FutachaDatabaseHistoryTables(private val database: FutachaDatabase) : HistoryTablesAccess {
    override val dao: HistoryDao = database.historyDao()

    override fun <T> inTransaction(block: () -> T): T = database.runInTransaction<T> { block() }

    override fun importMark(source: String): Long? =
        database.openHelper.writableDatabase
            .query("SELECT imported_at FROM ${MigrationStamp.IMPORT_TABLE} WHERE source = ?", arrayOf<Any?>(source))
            .use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    override fun writeImportMark(source: String, nowMillis: Long, rows: Int) {
        val db = database.openHelper.writableDatabase
        check(db.inTransaction()) { "the import mark is written in the import's transaction" }
        db.execSQL(
            "INSERT INTO ${MigrationStamp.IMPORT_TABLE}(source, imported_at, rows) VALUES(?, ?, ?)",
            arrayOf<Any?>(source, nowMillis, rows),
        )
    }

    override fun creationNumber(): String? = MigrationStamp.read(database.openHelper.writableDatabase)?.creationNumber
}
