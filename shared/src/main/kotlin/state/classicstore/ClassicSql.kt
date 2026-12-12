package com.valoser.futacha.shared.state.classicstore

import com.valoser.futacha.shared.util.lowerHex
import android.content.ContentValues
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQueryBuilder

/**
 * The SQL the compatibility store runs (design part 2, 2-3). Each method has the name, parameters and meaning of the
 * [SQLiteDatabase] method (or the [DatabaseUtils] helper) the store used before, so the store's code only changed the
 * receiver's type. [FrameworkCompatSql] runs them on the helper's database, [SupportCompatSql] on Room's.
 */
internal interface ClassicSql {
    fun query(
        table: String,
        columns: Array<out String?>?,
        selection: String?,
        selectionArgs: Array<out String?>?,
        groupBy: String?,
        having: String?,
        orderBy: String?
    ): Cursor

    fun query(
        table: String,
        columns: Array<out String?>?,
        selection: String?,
        selectionArgs: Array<out String?>?,
        groupBy: String?,
        having: String?,
        orderBy: String?,
        limit: String?
    ): Cursor

    fun rawQuery(sql: String, selectionArgs: Array<out String?>?): Cursor

    fun execSQL(sql: String)

    fun execSQL(sql: String, bindArgs: Array<out Any?>)

    fun insertWithOnConflict(table: String, nullColumnHack: String?, initialValues: ContentValues, conflictAlgorithm: Int): Long

    fun insertOrThrow(table: String, nullColumnHack: String?, values: ContentValues): Long

    fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<out String?>?): Int

    fun updateWithOnConflict(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<out String?>?,
        conflictAlgorithm: Int
    ): Int

    fun delete(table: String, whereClause: String?, whereArgs: Array<out String?>?): Int

    /** [DatabaseUtils.longForQuery]. */
    fun longForQuery(sql: String, selectionArgs: Array<out String?>?): Long

    /** [DatabaseUtils.queryNumEntries]. */
    fun queryNumEntries(table: String, selection: String?, selectionArgs: Array<out String?>?): Long

    /** `compileStatement(sql)` closed after one `simpleQueryForLong()`. */
    fun simpleQueryForLong(sql: String): Long

    fun beginTransaction()

    fun setTransactionSuccessful()

    fun endTransaction()
}

/** [ClassicSql] on a framework [SQLiteDatabase]: each call goes straight to the method of the same name. */
internal class FrameworkCompatSql(private val db: SQLiteDatabase) : ClassicSql {
    override fun query(
        table: String,
        columns: Array<out String?>?,
        selection: String?,
        selectionArgs: Array<out String?>?,
        groupBy: String?,
        having: String?,
        orderBy: String?
    ): Cursor = db.query(table, columns, selection, selectionArgs, groupBy, having, orderBy)

    override fun query(
        table: String,
        columns: Array<out String?>?,
        selection: String?,
        selectionArgs: Array<out String?>?,
        groupBy: String?,
        having: String?,
        orderBy: String?,
        limit: String?
    ): Cursor = db.query(table, columns, selection, selectionArgs, groupBy, having, orderBy, limit)

    override fun rawQuery(sql: String, selectionArgs: Array<out String?>?): Cursor = db.rawQuery(sql, selectionArgs)

    override fun execSQL(sql: String) = db.execSQL(sql)

    override fun execSQL(sql: String, bindArgs: Array<out Any?>) = db.execSQL(sql, bindArgs)

    override fun insertWithOnConflict(table: String, nullColumnHack: String?, initialValues: ContentValues, conflictAlgorithm: Int): Long =
        db.insertWithOnConflict(table, nullColumnHack, initialValues, conflictAlgorithm)

    override fun insertOrThrow(table: String, nullColumnHack: String?, values: ContentValues): Long =
        db.insertOrThrow(table, nullColumnHack, values)

    override fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<out String?>?): Int =
        db.update(table, values, whereClause, whereArgs)

    override fun updateWithOnConflict(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<out String?>?,
        conflictAlgorithm: Int
    ): Int = db.updateWithOnConflict(table, values, whereClause, whereArgs, conflictAlgorithm)

    override fun delete(table: String, whereClause: String?, whereArgs: Array<out String?>?): Int =
        db.delete(table, whereClause, whereArgs)

    override fun longForQuery(sql: String, selectionArgs: Array<out String?>?): Long =
        DatabaseUtils.longForQuery(db, sql, selectionArgs)

    override fun queryNumEntries(table: String, selection: String?, selectionArgs: Array<out String?>?): Long =
        DatabaseUtils.queryNumEntries(db, table, selection, selectionArgs)

    override fun simpleQueryForLong(sql: String): Long = db.compileStatement(sql).use { it.simpleQueryForLong() }

    override fun beginTransaction() = db.beginTransaction()

    override fun setTransactionSuccessful() = db.setTransactionSuccessful()

    override fun endTransaction() = db.endTransaction()
}

/**
 * [ClassicSql] on Room's [SupportSQLiteDatabase] (`FutachaDatabase.openHelper.writableDatabase`, design part 2, 2-3).
 * Each method keeps the meaning of the framework method of the same name: [query] builds its SQL with
 * [SupportSQLiteQueryBuilder], which writes the same text as `SQLiteQueryBuilder.buildQueryString`;
 * [insertWithOnConflict] is `insert(table, conflict, values)`; [insertOrThrow] is `insert(table, CONFLICT_ABORT, values)`
 * and still throws on a conflict; [longForQuery] and [queryNumEntries] bind and count as [DatabaseUtils] does. Not used
 * by the app yet: the store's comparison test runs on it (design part 2, 2-3 (b)).
 */
internal class SupportCompatSql(private val db: SupportSQLiteDatabase) : ClassicSql {
    override fun query(
        table: String,
        columns: Array<out String?>?,
        selection: String?,
        selectionArgs: Array<out String?>?,
        groupBy: String?,
        having: String?,
        orderBy: String?
    ): Cursor = query(table, columns, selection, selectionArgs, groupBy, having, orderBy, null)

    override fun query(
        table: String,
        columns: Array<out String?>?,
        selection: String?,
        selectionArgs: Array<out String?>?,
        groupBy: String?,
        having: String?,
        orderBy: String?,
        limit: String?
    ): Cursor {
        val builder = SupportSQLiteQueryBuilder.builder(table)
            .columns(columns?.map { requireNotNull(it) { "A null column name" } }?.toTypedArray())
            .selection(selection, selectionArgs?.let(::stringArgs))
            .groupBy(groupBy)
            .having(having)
            .orderBy(orderBy)
        if (limit != null) builder.limit(limit)
        return db.query(builder.create())
    }

    override fun rawQuery(sql: String, selectionArgs: Array<out String?>?): Cursor =
        db.query(sql, selectionArgs?.let(::stringArgs) ?: emptyArray())

    override fun execSQL(sql: String) = db.execSQL(sql)

    override fun execSQL(sql: String, bindArgs: Array<out Any?>) = db.execSQL(sql, bindArgs)

    override fun insertWithOnConflict(table: String, nullColumnHack: String?, initialValues: ContentValues, conflictAlgorithm: Int): Long =
        db.insert(table, conflictAlgorithm, initialValues)

    override fun insertOrThrow(table: String, nullColumnHack: String?, values: ContentValues): Long =
        db.insert(table, SQLiteDatabase.CONFLICT_ABORT, values)

    override fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<out String?>?): Int =
        db.update(table, SQLiteDatabase.CONFLICT_NONE, values, whereClause, whereArgs)

    override fun updateWithOnConflict(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<out String?>?,
        conflictAlgorithm: Int
    ): Int = db.update(table, conflictAlgorithm, values, whereClause, whereArgs)

    override fun delete(table: String, whereClause: String?, whereArgs: Array<out String?>?): Int =
        db.delete(table, whereClause, whereArgs)

    /** As [DatabaseUtils.longForQuery]: the arguments are bound as strings, and a null one is refused. */
    override fun longForQuery(sql: String, selectionArgs: Array<out String?>?): Long =
        db.compileStatement(sql).use { statement ->
            selectionArgs?.forEachIndexed { index, arg ->
                statement.bindString(index + 1, requireNotNull(arg) { "the bind value at index ${index + 1} is null" })
            }
            statement.simpleQueryForLong()
        }

    /** As [DatabaseUtils.queryNumEntries]. */
    override fun queryNumEntries(table: String, selection: String?, selectionArgs: Array<out String?>?): Long =
        longForQuery("select count(*) from $table" + if (selection.isNullOrEmpty()) "" else " where $selection", selectionArgs)

    override fun simpleQueryForLong(sql: String): Long = db.compileStatement(sql).use { it.simpleQueryForLong() }

    override fun beginTransaction() = db.beginTransaction()

    override fun setTransactionSuccessful() = db.setTransactionSuccessful()

    override fun endTransaction() = db.endTransaction()

    /** The framework binds selection arguments as strings and refuses a null one; so does this. */
    private fun stringArgs(args: Array<out String?>): Array<Any?> =
        Array(args.size) { index -> requireNotNull(args[index]) { "the bind value at index ${index + 1} is null" } }
}

/**
 * Records each call (before it runs) and passes it on to [delegate] unchanged: the statement log that design part 2,
 * 2-3 compares between the helper and Room.
 */
internal class RecordingCompatSql(
    private val delegate: ClassicSql,
    private val sink: (Statement) -> Unit
) : ClassicSql {
    /**
     * One call. [sql] is the SQL or the table, [selection] the selection or WHERE clause, [args] the selection or bind
     * arguments, [values] the ContentValues' keys and values in key order. Byte arrays are recorded as their content.
     */
    data class Statement(
        val method: String,
        val sql: String,
        val selection: String? = null,
        val args: List<String?>? = null,
        val conflictAlgorithm: Int? = null,
        val columns: List<String?>? = null,
        val values: List<Pair<String, String?>>? = null,
        val extra: List<String?> = emptyList()
    )

    private fun record(statement: Statement) = sink(statement)

    /** 12-S4: the connection itself, for the statements kept out of the log (ClassicWatchResultRows). */
    val unwrapped: ClassicSql get() = delegate

    override fun query(
        table: String,
        columns: Array<out String?>?,
        selection: String?,
        selectionArgs: Array<out String?>?,
        groupBy: String?,
        having: String?,
        orderBy: String?
    ): Cursor {
        record(Statement("query", table, selection, selectionArgs?.toList(), columns = columns?.toList(), extra = listOf(groupBy, having, orderBy)))
        return delegate.query(table, columns, selection, selectionArgs, groupBy, having, orderBy)
    }

    override fun query(
        table: String,
        columns: Array<out String?>?,
        selection: String?,
        selectionArgs: Array<out String?>?,
        groupBy: String?,
        having: String?,
        orderBy: String?,
        limit: String?
    ): Cursor {
        record(Statement("query", table, selection, selectionArgs?.toList(), columns = columns?.toList(), extra = listOf(groupBy, having, orderBy, limit)))
        return delegate.query(table, columns, selection, selectionArgs, groupBy, having, orderBy, limit)
    }

    override fun rawQuery(sql: String, selectionArgs: Array<out String?>?): Cursor {
        record(Statement("rawQuery", sql, args = selectionArgs?.toList()))
        return delegate.rawQuery(sql, selectionArgs)
    }

    override fun execSQL(sql: String) {
        record(Statement("execSQL", sql))
        delegate.execSQL(sql)
    }

    override fun execSQL(sql: String, bindArgs: Array<out Any?>) {
        record(Statement("execSQL", sql, args = bindArgs.map(::describe)))
        delegate.execSQL(sql, bindArgs)
    }

    override fun insertWithOnConflict(table: String, nullColumnHack: String?, initialValues: ContentValues, conflictAlgorithm: Int): Long {
        record(Statement("insertWithOnConflict", table, conflictAlgorithm = conflictAlgorithm, values = initialValues.entries(), extra = listOf(nullColumnHack)))
        return delegate.insertWithOnConflict(table, nullColumnHack, initialValues, conflictAlgorithm)
    }

    override fun insertOrThrow(table: String, nullColumnHack: String?, values: ContentValues): Long {
        record(Statement("insertOrThrow", table, values = values.entries(), extra = listOf(nullColumnHack)))
        return delegate.insertOrThrow(table, nullColumnHack, values)
    }

    override fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<out String?>?): Int {
        record(Statement("update", table, whereClause, whereArgs?.toList(), values = values.entries()))
        return delegate.update(table, values, whereClause, whereArgs)
    }

    override fun updateWithOnConflict(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<out String?>?,
        conflictAlgorithm: Int
    ): Int {
        record(Statement("updateWithOnConflict", table, whereClause, whereArgs?.toList(), conflictAlgorithm, values = values.entries()))
        return delegate.updateWithOnConflict(table, values, whereClause, whereArgs, conflictAlgorithm)
    }

    override fun delete(table: String, whereClause: String?, whereArgs: Array<out String?>?): Int {
        record(Statement("delete", table, whereClause, whereArgs?.toList()))
        return delegate.delete(table, whereClause, whereArgs)
    }

    override fun longForQuery(sql: String, selectionArgs: Array<out String?>?): Long {
        record(Statement("longForQuery", sql, args = selectionArgs?.toList()))
        return delegate.longForQuery(sql, selectionArgs)
    }

    override fun queryNumEntries(table: String, selection: String?, selectionArgs: Array<out String?>?): Long {
        record(Statement("queryNumEntries", table, selection, selectionArgs?.toList()))
        return delegate.queryNumEntries(table, selection, selectionArgs)
    }

    override fun simpleQueryForLong(sql: String): Long {
        record(Statement("simpleQueryForLong", sql))
        return delegate.simpleQueryForLong(sql)
    }

    override fun beginTransaction() {
        record(Statement("beginTransaction", ""))
        delegate.beginTransaction()
    }

    override fun setTransactionSuccessful() {
        record(Statement("setTransactionSuccessful", ""))
        delegate.setTransactionSuccessful()
    }

    override fun endTransaction() {
        record(Statement("endTransaction", ""))
        delegate.endTransaction()
    }

    private fun ContentValues.entries(): List<Pair<String, String?>> =
        keySet().sorted().map { key -> key to describe(get(key)) }

    private fun describe(value: Any?): String? = when (value) {
        null -> null
        is ByteArray -> "x'" + value.lowerHex() + "'"
        else -> "${value.javaClass.simpleName}:$value"
    }
}
