package com.valoser.futacha.shared.state.room

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.room.MigrationStamp.DatabaseState
import com.valoser.futacha.shared.state.room.MigrationStamp.Decision
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S0 (design 8-4): the creation number in the database and in the file, and what they decide together. */
@RunWith(RobolectricTestRunner::class)
class MigrationStampTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun everyCombinationOfTheTwoRecordsDecidesOneThing() {
        val n = "n-1"
        fun db(inFile: Boolean, imported: Int? = null) = DatabaseState(n, inFile, imported)
        val cases = listOf(
            Triple(null, null, Decision.Fresh),
            Triple(db(false), null, Decision.WriteFile(n)),
            Triple(db(false), n, Decision.MarkFileWritten),
            Triple(db(true), n, Decision.Import),
            Triple(db(true, 1), n, Decision.Done),
        )
        cases.forEach { (database, file, expected) -> assertEquals(expected, MigrationStamp.decide(database, file, importVersion = 1), "$database / $file") }
        val stops = listOf(
            null to n, // the database was made again (set aside, or deleted) while the file remembers the old one
            db(true) to null, // the file vanished after it was written
            db(true) to "other", // two different creations
            db(false) to "other",
        )
        stops.forEach { (database, file) -> assertTrue(MigrationStamp.decide(database, file, 1) is Decision.Stop, "$database / $file") }
        assertTrue(MigrationStamp.decide(db(true, 2), n, importVersion = 1) is Decision.Stop, "a newer import")
    }

    private fun helper(name: String): SupportSQLiteOpenHelper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) = db.execSQL("CREATE TABLE t(k TEXT PRIMARY KEY NOT NULL)")
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }).build()
    )

    @Test fun theRecordsGoThroughTheStepsAndTheImportMarkCommitsWithTheRows() {
        val file = MigrationNumberFile(File(context.noBackupFilesDir, "room-migration-number"))
        val h = helper("stamp.db")
        val db = h.writableDatabase
        assertEquals(Decision.Fresh, MigrationStamp.decide(MigrationStamp.read(db), file.read(), 1))
        val number = MigrationStamp.newCreationNumber()
        db.beginTransaction(); try { MigrationStamp.writeCreationNumber(db, number); db.setTransactionSuccessful() } finally { db.endTransaction() }
        assertEquals(Decision.WriteFile(number), MigrationStamp.decide(MigrationStamp.read(db), file.read(), 1))
        file.write(number)
        assertEquals(Decision.MarkFileWritten, MigrationStamp.decide(MigrationStamp.read(db), file.read(), 1))
        MigrationStamp.markNumberInFile(db)
        assertEquals(Decision.Import, MigrationStamp.decide(MigrationStamp.read(db), file.read(), 1))
        // An import that fails leaves neither rows nor the mark.
        db.beginTransaction()
        try { db.execSQL("INSERT INTO t VALUES('row')"); MigrationStamp.markImported(db, 1, 5L) } finally { db.endTransaction() }
        assertEquals(Decision.Import, MigrationStamp.decide(MigrationStamp.read(db), file.read(), 1))
        assertEquals(0, db.query("SELECT COUNT(*) FROM t").use { it.moveToFirst(); it.getInt(0) })
        db.beginTransaction()
        try { db.execSQL("INSERT INTO t VALUES('row')"); MigrationStamp.markImported(db, 1, 5L); db.setTransactionSuccessful() } finally { db.endTransaction() }
        assertEquals(Decision.Done, MigrationStamp.decide(MigrationStamp.read(db), file.read(), 1))
        h.close()
        // The database set aside and made again: the file still has the old number, so stop.
        context.deleteDatabase("stamp.db")
        val again = helper("stamp.db")
        assertNull(MigrationStamp.read(again.writableDatabase))
        assertTrue(MigrationStamp.decide(MigrationStamp.read(again.writableDatabase), file.read(), 1) is Decision.Stop)
        again.close()
    }

    @Test fun theFileReadsNothingWhenAbsentOrEmpty() {
        val target = File(context.noBackupFilesDir, "number-empty")
        assertNull(MigrationNumberFile(target).read())
        target.writeText("")
        assertNull(MigrationNumberFile(target).read())
    }
}
