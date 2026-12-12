package com.valoser.futacha.shared.classic

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteQueryBuilder
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQueryBuilder
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.ClassicSql
import com.valoser.futacha.shared.state.classicstore.FrameworkCompatSql
import com.valoser.futacha.shared.state.classicstore.SupportCompatSql
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S1 (design part 2, 2-3): [SupportCompatSql] means what [FrameworkCompatSql] means. Its query SQL is the text the
 * framework builds, and the same calls on two equal databases (one through each) return the same values, the same
 * rows, and the same exceptions (insertOrThrow on a conflict).
 */
@RunWith(RobolectricTestRunner::class)
class SupportCompatSqlTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val schema = listOf(
        "CREATE TABLE t (id TEXT PRIMARY KEY NOT NULL, n INTEGER NOT NULL, label TEXT, data BLOB, UNIQUE(label))",
        "INSERT INTO t VALUES ('a', 1, 'A', NULL), ('b', 2, 'B', x'01ff'), ('c', 2, NULL, NULL)",
    )

    @Test fun queriesBuildTheFrameworkSql() {
        data class Shape(val columns: Array<String>?, val where: String?, val groupBy: String?, val having: String?, val orderBy: String?, val limit: String?)
        listOf(
            Shape(null, null, null, null, null, null),
            Shape(arrayOf("id"), "n=?", null, null, null, null),
            Shape(arrayOf("id", "n", "label"), "n=? AND label IS NOT NULL", null, null, "n DESC, rowid DESC", "1"),
            Shape(arrayOf("n", "COUNT(*)"), null, "n", "COUNT(*)>1", "n", "4096"),
            Shape(arrayOf("id"), "", "", "", "", ""),
            Shape(arrayOf("id"), null, null, null, "id", " 2 , 3 "),
        ).forEach { shape ->
            val framework = SQLiteQueryBuilder.buildQueryString(false, "t", shape.columns, shape.where, shape.groupBy, shape.having, shape.orderBy, shape.limit)
            val builder = SupportSQLiteQueryBuilder.builder("t").columns(shape.columns).selection(shape.where, null)
                .groupBy(shape.groupBy).having(shape.having).orderBy(shape.orderBy)
            if (shape.limit != null) builder.limit(shape.limit)
            assertEquals(framework, builder.create().sql, "$shape")
        }
    }

    private fun framework(name: String): SQLiteDatabase {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        return SQLiteDatabase.openOrCreateDatabase(file, null).also { db -> schema.forEach(db::execSQL) }
    }

    private fun support(name: String): SupportSQLiteOpenHelper {
        context.deleteDatabase(name)
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) = schema.forEach(db::execSQL)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        )
    }

    private fun Cursor.rows(): List<List<Any?>> = use { c ->
        buildList {
            while (c.moveToNext()) add((0 until c.columnCount).map { i ->
                when (c.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                    Cursor.FIELD_TYPE_BLOB -> c.getBlob(i).toList()
                    else -> c.getString(i)
                }
            })
        }
    }

    private fun values(vararg pairs: Pair<String, Any?>) = ContentValues().apply {
        pairs.forEach { (key, value) ->
            when (value) {
                null -> putNull(key)
                is String -> put(key, value)
                is Long -> put(key, value)
                is Int -> put(key, value)
                is ByteArray -> put(key, value)
                else -> error("$value")
            }
        }
    }

    /** Every call the store makes, with its result (or its exception's class) and then the table. */
    private fun script(sql: ClassicSql): List<Any?> = buildList {
        fun attempt(block: () -> Any?) = add(runCatching(block).fold({ it }, { it.javaClass.name }))
        attempt { sql.query("t", null, null, null, null, null, "id").rows() }
        attempt { sql.query("t", arrayOf("id", "n"), "n=?", arrayOf("2"), null, null, "id DESC", "1").rows() }
        attempt { sql.query("t", arrayOf("n", "COUNT(*)"), null, null, "n", "COUNT(*)>1", "n").rows() }
        attempt { sql.rawQuery("SELECT id FROM t WHERE n=? ORDER BY id", arrayOf("2")).rows() }
        attempt { sql.insertWithOnConflict("t", null, values("id" to "d", "n" to 4L, "label" to "D"), SQLiteDatabase.CONFLICT_REPLACE) }
        attempt { sql.insertWithOnConflict("t", null, values("id" to "a", "n" to 9L, "label" to "A2"), SQLiteDatabase.CONFLICT_REPLACE) }
        attempt { sql.insertWithOnConflict("t", null, values("id" to "b", "n" to 9L), SQLiteDatabase.CONFLICT_IGNORE) }
        attempt { sql.insertOrThrow("t", null, values("id" to "e", "n" to 5, "data" to byteArrayOf(1, 2))) }
        attempt { sql.insertOrThrow("t", null, values("id" to "e", "n" to 6)) }
        attempt { sql.insertOrThrow("t", null, values("id" to "f", "n" to 6, "label" to "D")) }
        attempt { sql.update("t", values("n" to 7L), "n=?", arrayOf("2")) }
        attempt { sql.update("t", values("label" to "B"), "id=?", arrayOf("d")) }
        attempt { sql.updateWithOnConflict("t", values("label" to "B"), "id=?", arrayOf("d"), SQLiteDatabase.CONFLICT_IGNORE) }
        attempt { sql.longForQuery("SELECT COUNT(*) FROM t WHERE n=?", arrayOf("7")) }
        attempt { sql.queryNumEntries("t", "n>?", arrayOf("4")) }
        attempt { sql.queryNumEntries("t", null, null) }
        attempt { sql.simpleQueryForLong("SELECT MAX(n) FROM t") }
        attempt { sql.execSQL("UPDATE t SET n=n+1 WHERE id=?", arrayOf<Any?>("a")) }
        sql.beginTransaction()
        try {
            attempt { sql.delete("t", "id=?", arrayOf("c")) }
            sql.setTransactionSuccessful()
        } finally {
            sql.endTransaction()
        }
        sql.beginTransaction()
        try {
            attempt { sql.delete("t", null, null) }
        } finally {
            sql.endTransaction()
        }
        attempt { sql.query("t", arrayOf("id", "n", "label", "data"), null, null, null, null, "id").rows() }
    }

    @Test fun theSameCallsGiveTheSameResultsAndExceptions() {
        val framework = framework("support-compat-sql-framework.db")
        val helper = support("support-compat-sql-room.db")
        try {
            val expected = script(FrameworkCompatSql(framework))
            val actual = script(SupportCompatSql(helper.writableDatabase))
            assertEquals(expected, actual)
            assertEquals(SQLiteConstraintException::class.java.name, actual[8], "insertOrThrow throws on a conflict: $actual")
            assertEquals(-1L, actual[6], "An ignored insert returns -1: $actual")
            assertFailsWith<SQLiteConstraintException> {
                SupportCompatSql(helper.writableDatabase).insertOrThrow("t", null, values("id" to "a", "n" to 1))
            }
        } finally {
            framework.close()
            helper.close()
            context.deleteDatabase("support-compat-sql-framework.db")
            context.deleteDatabase("support-compat-sql-room.db")
        }
    }
}
