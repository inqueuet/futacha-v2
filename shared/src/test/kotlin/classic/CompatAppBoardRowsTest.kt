package com.valoser.futacha.shared.classic

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.ClassicAppBoardRows
import com.valoser.futacha.shared.state.classicstore.ClassicDatabaseSchema
import com.valoser.futacha.shared.state.classicstore.FrameworkCompatSql
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.room.compat.CompatSchema15
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatBoardKey

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §2-1): both board lists in compat_board's rows. Any pair of lists written and
 * read again comes back the same (order, names, duplicates, the tutorial, other sites, the benchmark's overlap), the
 * compatibility rows keep their own columns, and a `compat_listed = 0` row no board is tied to any more goes.
 */
@RunWith(RobolectricTestRunner::class)
class CompatAppBoardRowsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Every database a test opened; closed after it (they were left open, and Robolectric's CloseGuard warned). */
    private val opened = mutableListOf<SQLiteDatabase>()

    @kotlin.test.AfterTest fun closeTheDatabases() {
        opened.forEach { it.close() }
        opened.clear()
    }

    private fun database(name: String): SQLiteDatabase {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            ClassicDatabaseSchema.createStatements.forEach(db::execSQL)
            CompatSchema15.migration15To16.forEach(db::execSQL)
        } catch (failure: Throwable) {
            db.close()
            throw failure
        }
        return db.also { opened += it }
    }

    private val officialBoards = listOf(
        "https://may.2chan.net/b/", "https://img.2chan.net/b/", "https://dat.2chan.net/b/", "https://jun.2chan.net/jun/",
        "https://may.2chan.net/27/", "https://dec.2chan.net/up2/", "https://zip.2chan.net/1/", "https://cgi.2chan.net/f/",
    )
    private val tutorial = "https://www.example.com/t/"
    private val otherSites = listOf("https://nijiurachan.net/b/ai2/", "https://example.org/board/", "https://not.a.board/x")

    private fun compatBoard(url: String, sortOrder: Int, original: String = url): ClassicBoard {
        val canonical = checkNotNull(canonicalizeBoardUrl(url)) { url }
        return ClassicBoard(compatBoardKey(canonical), "名前$sortOrder", canonical, original, sortOrder)
    }

    private fun insertCompat(db: SQLiteDatabase, boards: List<ClassicBoard>) = boards.forEach { b ->
        db.insertOrThrow("compat_board", null, ContentValues().apply {
            put("board_key", b.key); put("name", b.name); put("canonical_url", b.canonicalUrl)
            put("original_url", b.originalUrl); put("sort_order", b.sortOrder)
        })
    }

    private fun summary(url: String, i: Int, random: Random) = BoardSummary(
        id = "id$i", name = if (random.nextInt(5) == 0) "" else "板$i", category = listOf("", "その他", "互換モード").random(random),
        url = url, description = if (random.nextBoolean()) "説明$i" else "", pinned = random.nextInt(4) == 0,
    )

    private fun randomAppList(random: Random, compat: List<ClassicBoard>): List<BoardSummary> {
        val urls = buildList {
            repeat(random.nextInt(0, 14)) {
                add(when (random.nextInt(6)) {
                    0 -> tutorial
                    1 -> otherSites.random(random)
                    2 -> officialBoards.random(random).replace("https://", "http://") // the same key, another identity
                    3 -> compat.randomOrNull(random)?.originalUrl ?: tutorial // the benchmark's overlap, or a key
                    else -> officialBoards.random(random)
                })
            }
        }
        return urls.mapIndexed { i, url -> summary(url, i, random) }
    }

    private fun write(db: SQLiteDatabase, boards: List<BoardSummary>) {
        db.beginTransaction()
        try {
            ClassicAppBoardRows.writeAppBoards(FrameworkCompatSql(db), boards)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    @Test fun anyPairOfListsComesBackTheSame() {
        val db = database("app-board-rows-property.db")
        val sql = FrameworkCompatSql(db)
        val random = Random(20261207)
        repeat(300) { round ->
            db.execSQL("DELETE FROM compat_board")
            val compat = officialBoards.shuffled(random).take(random.nextInt(0, officialBoards.size + 1))
                .mapIndexed { i, url -> compatBoard(url, sortOrder = random.nextInt(0, 3), original = if (random.nextInt(4) == 0) tutorial else url) }
                .distinctBy { it.key }
            insertCompat(db, compat)
            val expectedCompat = compat.sortedWith(compareBy({ it.sortOrder }, { it.key }))
            repeat(4) { step ->
                val app = randomAppList(random, compat)
                write(db, app)
                assertEquals(app, ClassicAppBoardRows.readAppBoards(sql), "round $round step $step: the AppState list")
                assertEquals(expectedCompat, ClassicAppBoardRows.readCompatBoards(sql), "round $round step $step: the compatibility list")
                val appOnly = db.rawQuery("SELECT COUNT(*) FROM compat_board WHERE compat_listed = 0", null).use { it.moveToFirst(); it.getInt(0) }
                val orphans = db.rawQuery("SELECT COUNT(*) FROM compat_board WHERE compat_listed = 0 AND app_position IS NULL", null).use { it.moveToFirst(); it.getInt(0) }
                assertEquals(0, orphans, "round $round step $step: a compat_listed = 0 row without a board stays")
                assertTrue(appOnly <= app.size)
            }
        }
    }

    @Test fun eachKindOfBoardTheCompatibilityListCannotHoldGetsItsOwnRow() {
        val db = database("app-board-rows-kinds.db")
        val sql = FrameworkCompatSql(db)
        val may = compatBoard("https://may.2chan.net/b/", 0)
        val img = compatBoard("https://img.2chan.net/b/", 1, original = tutorial) // the benchmark's tutorial on img's key
        insertCompat(db, listOf(may, img))
        val app = listOf(
            BoardSummary("1", "虹裏", "", "https://may.2chan.net/b/", ""),
            BoardSummary("2", "虹裏 2つ目", "", "http://may.2chan.net/b/futaba.php", ""), // the same key: its own row
            BoardSummary("3", "チュートリアル", "", tutorial, ""), // tied to img's row by original_url
            BoardSummary("4", "あいもげ", "", "https://nijiurachan.net/b/ai2/", ""),
        )
        write(db, app)
        assertEquals(app, ClassicAppBoardRows.readAppBoards(sql))
        val rows = db.rawQuery("SELECT board_key, compat_listed, app_position FROM compat_board ORDER BY app_position", null).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getInt(1), c.getInt(2))) }
        }
        assertEquals(listOf(may.key, null, img.key, null), rows.map { (key, listed, _) -> key.takeIf { listed == 1 } })
        assertTrue(rows.filter { it.second == 0 }.all { it.first.startsWith(ClassicAppBoardRows.APP_ONLY_KEY_PREFIX) })
        assertEquals(listOf(may, img), ClassicAppBoardRows.readCompatBoards(sql), "the compatibility columns as they were")

        // The second write ties again; the rows left without a board go, the compatibility rows stay.
        write(db, listOf(app[2]))
        assertEquals(listOf(app[2]), ClassicAppBoardRows.readAppBoards(sql))
        assertEquals(0, db.rawQuery("SELECT COUNT(*) FROM compat_board WHERE compat_listed = 0", null).use { it.moveToFirst(); it.getInt(0) })
        assertEquals(listOf(may, img), ClassicAppBoardRows.readCompatBoards(sql))
    }

    @Test fun writingTheSameListAgainWritesNothing() {
        val db = database("app-board-rows-again.db")
        insertCompat(db, listOf(compatBoard("https://may.2chan.net/b/", 0)))
        val app = listOf(BoardSummary("1", "虹裏", "", "https://may.2chan.net/b/", ""), BoardSummary("2", "", "", tutorial, ""))
        write(db, app)
        db.beginTransaction()
        val written = try { ClassicAppBoardRows.writeAppBoards(FrameworkCompatSql(db), app) } finally { db.endTransaction() }
        assertEquals(0, written)
    }
}
