package com.valoser.futacha.shared.state.classicstore

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Downgrade policy for the compatibility database.
 *
 * Every migration so far only adds tables or columns (new columns carry
 * defaults), so an older build can keep using a newer database as long as
 * every table and column it reads is still present and no newer column must be
 * filled on insert. Such a database is kept as is and the newer version is
 * recorded, so reinstalling the newer build skips the migrations that were
 * already applied instead of failing on, e.g., a duplicate ADD COLUMN.
 * Anything else is set aside (renamed, never deleted) and this build starts
 * with a fresh database instead of failing to launch.
 */
const val CLASSIC_SCHEMA_APPLIED_VERSION_METADATA_KEY = "schema.appliedVersion"

data class ClassicSchemaColumn(
    val name: String,
    val notNull: Boolean,
    val hasDefault: Boolean,
    val primaryKey: Boolean
)

class IncompatibleNewerCompatibilityDatabaseException(
    val databaseVersion: Int,
    reasons: List<String>
) : IllegalStateException(
    "Compatibility DB version $databaseVersion is not readable by this build: ${reasons.take(5).joinToString()}"
)

/** Lists why a newer schema cannot be used by this build; empty when it can. */
fun classicDowngradeIncompatibilities(
    expected: Map<String, List<ClassicSchemaColumn>>,
    actual: Map<String, List<ClassicSchemaColumn>>
): List<String> {
    val actualTables = actual.mapKeys { it.key.lowercase() }
    return buildList {
        expected.forEach { (table, expectedColumns) ->
            val actualColumns = actualTables[table.lowercase()]
            if (actualColumns == null) {
                add("missing table $table")
                return@forEach
            }
            val actualNames = actualColumns.mapTo(mutableSetOf()) { it.name.lowercase() }
            val expectedNames = expectedColumns.mapTo(mutableSetOf()) { it.name.lowercase() }
            expectedColumns.filter { it.name.lowercase() !in actualNames }
                .forEach { add("missing column $table.${it.name}") }
            // A column this build knows that became NOT NULL without a default (audit 34): this build's inserts may
            // leave it out or write null, as its own schema allows.
            val expectedByName = expectedColumns.associateBy { it.name.lowercase() }
            actualColumns.forEach { column ->
                val known = expectedByName[column.name.lowercase()] ?: return@forEach
                val stricter = column.notNull && !column.hasDefault && !column.primaryKey &&
                    (!known.notNull || known.hasDefault)
                if (stricter) add("stricter column $table.${column.name}")
            }
            // Inserts from this build leave unknown columns empty.
            actualColumns.filter {
                it.name.lowercase() !in expectedNames && it.notNull && !it.hasDefault && !it.primaryKey
            }.forEach { add("required column $table.${it.name}") }
        }
    }
}

/**
 * Whether a column's declared default (PRAGMA table_info's `dflt_value`) fills it on an insert that leaves it out.
 * `DEFAULT NULL` is reported as the text NULL and fills nothing (audit 33), so a NOT NULL column with it is required.
 */
fun classicColumnHasUsableDefault(declaredDefault: String?): Boolean =
    declaredDefault != null && !declaredDefault.trim().trim('(', ')').trim().equals("NULL", ignoreCase = true)

fun SQLiteDatabase.classicSchemaColumns(): Map<String, List<ClassicSchemaColumn>> {
    val tables = rawQuery(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata'",
        null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    return tables.associateWith { table ->
        rawQuery("PRAGMA table_info(\"${table.replace("\"", "\"\"")}\")", null).use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            val notNull = cursor.getColumnIndexOrThrow("notnull")
            val default = cursor.getColumnIndexOrThrow("dflt_value")
            val primaryKey = cursor.getColumnIndexOrThrow("pk")
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ClassicSchemaColumn(
                            name = cursor.getString(name),
                            notNull = cursor.getInt(notNull) != 0,
                            hasDefault = classicColumnHasUsableDefault(if (cursor.isNull(default)) null else cursor.getString(default)),
                            primaryKey = cursor.getInt(primaryKey) != 0
                        )
                    )
                }
            }
        }
    }
}

/** Keeps a compatible newer database, or throws so the caller can set it aside. */
fun SQLiteDatabase.acceptCompatibilityDatabaseDowngrade(
    oldVersion: Int,
    createStatements: List<String>
) {
    val expected = SQLiteDatabase.create(null).use { schema ->
        createStatements.forEach(schema::execSQL)
        schema.classicSchemaColumns()
    }
    val reasons = classicDowngradeIncompatibilities(expected, classicSchemaColumns())
    if (reasons.isNotEmpty()) throw IncompatibleNewerCompatibilityDatabaseException(oldVersion, reasons)
    val recorded = classicAppliedSchemaVersion() ?: 0
    if (oldVersion > recorded) {
        val values = ContentValues().apply {
            put("key", CLASSIC_SCHEMA_APPLIED_VERSION_METADATA_KEY)
            put("value", oldVersion.toString())
        }
        insertWithOnConflict("compat_metadata", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }
}

/** The newest schema version whose migrations already ran on this file, if it was downgraded. */
fun SQLiteDatabase.classicAppliedSchemaVersion(): Int? {
    val hasMetadata = rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='compat_metadata'", null
    ).use { it.moveToFirst() }
    if (!hasMetadata) return null
    return query(
        "compat_metadata", arrayOf("value"), "key=?", arrayOf(CLASSIC_SCHEMA_APPLIED_VERSION_METADATA_KEY),
        null, null, null, "1"
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).toIntOrNull() else null }
}

/** Clears the downgrade marker once the schema has caught up with it. */
fun SQLiteDatabase.clearCompatAppliedSchemaVersionUpTo(version: Int) {
    val recorded = classicAppliedSchemaVersion() ?: return
    if (recorded <= version) {
        delete("compat_metadata", "key=?", arrayOf(CLASSIC_SCHEMA_APPLIED_VERSION_METADATA_KEY))
    }
}

/**
 * Renames the database and its journal files so their data stays recoverable. They move together or not at all
 * (audit 32): the journals go first and the database last, and when one cannot be moved the ones already moved are
 * put back, so a fresh database never opens beside the old one's WAL and the old database never loses its journal.
 */
fun setAsideIncompatibleCompatibilityDatabase(databaseFile: File, version: Int, nowMillis: Long): File {
    val target = File(databaseFile.parentFile, "${databaseFile.name}.newer-v$version-$nowMillis")
    val moved = mutableListOf<Pair<File, File>>()
    listOf("-wal", "-shm", "-journal", "").forEach { suffix ->
        val source = File(databaseFile.path + suffix)
        if (!source.exists()) return@forEach
        val destination = File(target.path + suffix)
        if (!destination.exists() && source.renameTo(destination)) {
            moved += source to destination
            return@forEach
        }
        val restored = moved.asReversed().all { (original, aside) -> aside.renameTo(original) }
        error(
            if (restored) "Could not set aside ${source.name}; nothing was moved"
            else "Could not set aside ${source.name}, and the files moved could not all be put back"
        )
    }
    return target
}
