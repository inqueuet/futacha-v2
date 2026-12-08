package com.valoser.futacha.shared.state.roomexp

import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.RoomDatabase

/*
 * 12-S0 (design 8-2): small Room databases, each over a table written by hand in SQL the way the compatibility
 * database writes its tables, to see what Room's schema check accepts. Test sources only.
 */

// 1: columns declared in another order than the table's.
@Entity(tableName = "e1")
data class E1Row(val c: String?, val b: Long, @PrimaryKey val a: String)
@Database(entities = [E1Row::class], version = 1, exportSchema = false)
abstract class E1Db : RoomDatabase()

// 2: a column UNIQUE constraint (SQLite's sqlite_autoindex), with no index declared, and with one declared.
@Entity(tableName = "e2")
data class E2Row(@PrimaryKey @ColumnInfo(name = "board_key") val boardKey: String, @ColumnInfo(name = "canonical_url") val canonicalUrl: String)
@Database(entities = [E2Row::class], version = 1, exportSchema = false)
abstract class E2Db : RoomDatabase()

@Entity(tableName = "e2", indices = [Index(value = ["canonical_url"], unique = true)])
data class E2IndexedRow(@PrimaryKey @ColumnInfo(name = "board_key") val boardKey: String, @ColumnInfo(name = "canonical_url") val canonicalUrl: String)
@Database(entities = [E2IndexedRow::class], version = 1, exportSchema = false)
abstract class E2IndexedDb : RoomDatabase()

// 3: a DEFAULT only in the database; the entity says nothing, the same, or another default.
@Entity(tableName = "e3")
data class E3Row(@PrimaryKey val k: String, val n: Long)
@Database(entities = [E3Row::class], version = 1, exportSchema = false)
abstract class E3Db : RoomDatabase()

@Entity(tableName = "e3")
data class E3SameDefaultRow(@PrimaryKey val k: String, @ColumnInfo(defaultValue = "0") val n: Long)
@Database(entities = [E3SameDefaultRow::class], version = 1, exportSchema = false)
abstract class E3SameDefaultDb : RoomDatabase()

@Entity(tableName = "e3")
data class E3OtherDefaultRow(@PrimaryKey val k: String, @ColumnInfo(defaultValue = "1") val n: Long)
@Database(entities = [E3OtherDefaultRow::class], version = 1, exportSchema = false)
abstract class E3OtherDefaultDb : RoomDatabase()

// 4 and 6: compat_workspace's nullable INTEGER PRIMARY KEY with a CHECK.
@Entity(tableName = "e4")
data class E4Row(
    @PrimaryKey @ColumnInfo(name = "singleton_id") val singletonId: Long?,
    @ColumnInfo(name = "selector_presentation") val selectorPresentation: String,
)
@Database(entities = [E4Row::class], version = 1, exportSchema = false)
abstract class E4Db : RoomDatabase()

// 5: the file also has tables with no entity (compat_draft, android_metadata) - reuses E1.

// 7: indexes: name, columns and order the same; the entity without the index; another order.
@Entity(tableName = "e7", indices = [Index(value = ["t"], name = "e7_t_idx", orders = [Index.Order.DESC])])
data class E7Row(@PrimaryKey val k: String, val t: Long)
@Database(entities = [E7Row::class], version = 1, exportSchema = false)
abstract class E7Db : RoomDatabase()

@Entity(tableName = "e7")
data class E7NoIndexRow(@PrimaryKey val k: String, val t: Long)
@Database(entities = [E7NoIndexRow::class], version = 1, exportSchema = false)
abstract class E7NoIndexDb : RoomDatabase()

@Entity(tableName = "e7", indices = [Index(value = ["t"], name = "e7_t_idx")])
data class E7AscRow(@PrimaryKey val k: String, val t: Long)
@Database(entities = [E7AscRow::class], version = 1, exportSchema = false)
abstract class E7AscDb : RoomDatabase()

// 8: compat_post's composite key, in the table's order and in another.
@Entity(tableName = "e8", primaryKeys = ["tab_key", "revision", "position"])
data class E8Row(@ColumnInfo(name = "tab_key") val tabKey: String, val revision: Long, val position: Long, @ColumnInfo(name = "post_json") val postJson: String)
@Database(entities = [E8Row::class], version = 1, exportSchema = false)
abstract class E8Db : RoomDatabase()

@Entity(tableName = "e8", primaryKeys = ["revision", "tab_key", "position"])
data class E8OtherOrderRow(@ColumnInfo(name = "tab_key") val tabKey: String, val revision: Long, val position: Long, @ColumnInfo(name = "post_json") val postJson: String)
@Database(entities = [E8OtherOrderRow::class], version = 1, exportSchema = false)
abstract class E8OtherOrderDb : RoomDatabase()

// 9: a foreign key as compat_tab's to compat_board, the same and with another ON DELETE.
@Entity(tableName = "e9_board")
data class E9Board(@PrimaryKey @ColumnInfo(name = "board_key") val boardKey: String)

@Entity(
    tableName = "e9_tab",
    foreignKeys = [ForeignKey(entity = E9Board::class, parentColumns = ["board_key"], childColumns = ["board_key"], onDelete = ForeignKey.CASCADE)],
)
data class E9Tab(@PrimaryKey @ColumnInfo(name = "tab_key") val tabKey: String, @ColumnInfo(name = "board_key") val boardKey: String)
@Database(entities = [E9Board::class, E9Tab::class], version = 1, exportSchema = false)
abstract class E9Db : RoomDatabase()
@Database(entities = [E9Board::class, E9Tab::class], version = 2, exportSchema = false)
abstract class E9V2Db : RoomDatabase()

@Entity(
    tableName = "e9_tab",
    foreignKeys = [ForeignKey(entity = E9Board::class, parentColumns = ["board_key"], childColumns = ["board_key"], onDelete = ForeignKey.NO_ACTION)],
)
data class E9TabNoAction(@PrimaryKey @ColumnInfo(name = "tab_key") val tabKey: String, @ColumnInfo(name = "board_key") val boardKey: String)
@Database(entities = [E9Board::class, E9TabNoAction::class], version = 1, exportSchema = false)
abstract class E9NoActionDb : RoomDatabase()

// 10, 11, 12, 13, 14, 15: one table, at version 2.
@Entity(tableName = "e10")
data class E10Row(@PrimaryKey val k: String, val v: String)
@Database(entities = [E10Row::class], version = 2, exportSchema = false)
abstract class E10Db : RoomDatabase()
