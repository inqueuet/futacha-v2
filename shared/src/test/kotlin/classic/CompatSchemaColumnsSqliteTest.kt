package com.valoser.futacha.compat

import android.database.sqlite.SQLiteDatabase
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.state.classicstore.ClassicSchemaColumn
import com.valoser.futacha.shared.state.classicstore.classicDowngradeIncompatibilities
import com.valoser.futacha.shared.state.classicstore.classicSchemaColumns

@RunWith(RobolectricTestRunner::class)
class CompatSchemaColumnsSqliteTest {
    // Audit 33: what SQLite itself reports for DEFAULT NULL is read as no default.
    @Test
    fun aNotNullColumnDeclaredDefaultNullIsRequired() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE compat_tab (tab_key TEXT PRIMARY KEY, title TEXT NOT NULL, future TEXT NOT NULL DEFAULT NULL, flag INTEGER NOT NULL DEFAULT 0)")
            val columns = db.classicSchemaColumns().getValue("compat_tab").associateBy { it.name }
            assertFalse(columns.getValue("future").hasDefault)
            assertTrue(columns.getValue("flag").hasDefault)
            val expected = mapOf("compat_tab" to listOf(
                ClassicSchemaColumn("tab_key", notNull = false, hasDefault = false, primaryKey = true),
                ClassicSchemaColumn("title", notNull = true, hasDefault = false, primaryKey = false),
            ))
            assertEquals(listOf("required column compat_tab.future"), classicDowngradeIncompatibilities(expected, db.classicSchemaColumns()))
        }
    }
}
