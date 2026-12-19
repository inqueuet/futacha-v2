package com.valoser.futacha

import com.valoser.futacha.shared.classic.CatalogDroppedTracking
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.ClassicDatabaseSchema
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseStoppedException
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.model.CatalogItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.cancellation.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompatibilityDatabaseMigrationInstrumentedTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private var openStore: AndroidCompatibilityStore? = null
    private var extraDatabaseName: String? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        databaseName = "compat_migration_${System.currentTimeMillis()}.db"
    }

    @After
    fun tearDown() {
        openStore?.let { runBlocking { it.closeForTest() } }
        openStore = null
        context.deleteDatabase(databaseName)
        extraDatabaseName?.let(context::deleteDatabase)
        extraDatabaseName = null
    }

    @Test
    fun version12To13_preservesDraftAndPersistsHandwriting() = runBlocking {
        val statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/12.sql").bufferedReader().useLines { lines ->
                lines.map(String::trim).filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }.toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            statements.forEach(db::execSQL)
            db.execSQL("INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES('img','img','https://img.2chan.net/b/','https://img.2chan.net/b/',0)")
            db.execSQL("INSERT INTO compat_build_draft(board_key,name,email,subject,comment,attachment_uri,delete_key,updated_at) VALUES('img','','','','preserve me','drawing.png','key',1)")
        }
        var store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        val old = checkNotNull(store.loadBuildDraft("img"))
        assertEquals("preserve me", old.comment)
        assertEquals(false, old.attachmentIsHandwriting)
        store.saveBuildDraft(old.copy(attachmentIsHandwriting = true))
        store.closeForTest()
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        assertEquals(true, store.loadBuildDraft("img")?.attachmentIsHandwriting)
    }

    @Test
    fun version11To12_backfillsThreadCacheSizeWithoutScanningPostsLater() = runBlocking {
        val statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/11.sql").bufferedReader().useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        val posts = listOf("{\"postNo\":\"1\"}", "{\"c\":\"あ\"}")
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            statements.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_thread_snapshot(tab_key,revision,fetched_at,board_title,expires_label,deleted_notice) VALUES(?,?,?,?,?,?)",
                arrayOf<Any?>("tab12", 3L, 10L, "虹裏", null, "削除")
            )
            posts.forEachIndexed { position, postJson ->
                db.execSQL(
                    "INSERT INTO compat_post(tab_key,revision,position,post_json) VALUES(?,?,?,?)",
                    arrayOf<Any?>("tab12", 3L, position, postJson)
                )
            }
            // A stale revision's rows are not part of the cached thread.
            db.execSQL(
                "INSERT INTO compat_post(tab_key,revision,position,post_json) VALUES(?,?,?,?)",
                arrayOf<Any?>("tab12", 2L, 0, "{\"stale\":true}")
            )
            assertEquals(11, db.version)
        }
        val expectedBytes = posts.sumOf { it.encodeToByteArray().size } +
            "tab12".encodeToByteArray().size + "虹裏".encodeToByteArray().size +
            "削除".encodeToByteArray().size + 32

        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        assertEquals(expectedBytes.toLong(), store.threadSnapshotCacheUsageBytes())
        store.closeForTest()
        openStore = null

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(expectedBytes, db.scalarInt("SELECT byte_count FROM compat_thread_snapshot WHERE tab_key='tab12'"))
        }
    }

    @Test
    fun version10To11_keepsTabsAndPersistsRefreshOnActivationAndDeletedFlags() = runBlocking {
        val statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/10.sql").bufferedReader().useLines { lines ->
                lines.map(String::trim).filter { it.isNotEmpty() && !it.startsWith("--") }.toList()
            }
        val boardUrl = "https://may.2chan.net/b/"
        val threadUrl = "${boardUrl}res/77.htm"
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            statements.forEach(db::execSQL)
            db.execSQL("INSERT INTO compat_board VALUES(?, ?, ?, ?, ?)", arrayOf<Any?>("may-b", "虹裏", boardUrl, boardUrl, 0))
            db.execSQL(
                "INSERT INTO compat_tab VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>("tab77", threadUrl, threadUrl, "may-b", "虹裏", "77", "old", null, 3, 1, 0, 0, 0, 0, 1, 10L, 20L, "{}", 0L)
            )
            assertEquals(10, db.version)
        }
        var store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        val migrated = store.tabs.first().single()
        assertEquals("tab77", migrated.key)
        assertTrue(migrated.favorite)
        assertEquals(false, migrated.isDeleted)
        assertEquals(false, migrated.refreshOnActivation)
        store.updateTab(migrated.copy(isDeleted = true, refreshOnActivation = true))
        store.closeForTest()
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        val reloaded = store.tabs.first().single()
        assertTrue(reloaded.isDeleted)
        assertTrue(reloaded.refreshOnActivation)
        assertEquals(FutachaDatabase.VERSION, context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { it.version })
    }

    @Test
    fun version9To10_preservesHistoryThenTracksVisitsInsteadOfRefreshCompletion() = runBlocking {
        val statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/9.sql").bufferedReader().useLines { lines ->
                lines.map(String::trim).filter { it.isNotEmpty() && !it.startsWith("--") }.toList()
            }
        val boardUrl = "https://may.2chan.net/b/"
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            statements.forEach(db::execSQL)
            db.execSQL("INSERT INTO compat_board VALUES(?, ?, ?, ?, ?)", arrayOf<Any?>("may-b", "虹裏", boardUrl, boardUrl, 0))
            for ((id, time) in listOf("1" to 100L, "2" to 200L)) {
                val url = "${boardUrl}res/$id.htm"
                db.execSQL("INSERT INTO compat_history VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(url, url, "may-b", "虹裏", id, id, null, 1, time, "{}"))
            }
        }
        var store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        assertEquals(listOf("2", "1"), store.history.first().map { it.threadNo })
        val a = store.history.first().last()
        val b = store.history.first().first()
        store.upsertHistory(a.copy(contentUpdatedAtEpochMillis = 300, replyCount = 42))
        assertEquals(listOf("2", "1"), store.history.first().map { it.threadNo })
        assertEquals(42, store.history.first().last().replyCount)
        store.recordHistoryVisit(a.copy(lastVisitedEpochMillis = 201))
        store.upsertHistory(b.copy(contentUpdatedAtEpochMillis = 400))
        store.closeForTest()
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        assertEquals(listOf("1", "2"), store.history.first().map { it.threadNo })
        assertEquals(listOf(201L, 200L), store.history.first().map { it.lastVisitedEpochMillis })
        store.deleteHistory(a.canonicalUrl)
        store.upsertHistory(a.copy(contentUpdatedAtEpochMillis = 500))
        assertEquals(listOf("2"), store.history.first().map { it.threadNo })
    }

    @Test
    fun version13To14_addsTheSharedTablesAndKeepsEveryRow() = runBlocking {
        val statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/13.sql").bufferedReader().useLines { lines ->
                lines.map(String::trim).filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }.toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            statements.forEach(db::execSQL)
            db.execSQL("INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES('img','img','https://img.2chan.net/b/','https://img.2chan.net/b/',0)")
            db.execSQL("INSERT INTO compat_build_draft(board_key,name,email,subject,comment,attachment_uri,delete_key,updated_at) VALUES('img','','','','keep me',NULL,'key',1)")
        }
        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        assertEquals("keep me", checkNotNull(store.loadBuildDraft("img")).comment)
        store.closeForTest()
        openStore = null
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            // Both tables exist and are empty; a tab view goes with its tab (ON DELETE CASCADE).
            db.rawQuery("SELECT COUNT(*) FROM compat_tab_view", null).use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
            db.rawQuery("SELECT COUNT(*) FROM compat_draft", null).use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test
    fun tabViewsAreKeptPerProfileInOrderAndGoWithTheirTab() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        fun threadUrl(no: Int) = "${boardUrl}res/$no.htm"
        fun tab(no: Int) = ClassicTab(
            compatTabKey(threadUrl(no)), threadUrl(no), threadUrl(no), compatBoardKey(boardUrl), "板", "$no", "スレ$no",
            replyCount = 1, insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L
        )
        fun view(no: Int, profile: String, ordinal: Int) = ClassicSharedTabView(compatTabKey(threadUrl(no)), profile, ordinal, 5L)
        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        store.importModernBoards(listOf(BoardSummary("m", "板", "", boardUrl, "")))
        (1..3).forEach { store.openTab(tab(it)) }
        store.replaceTabViews("futaber", listOf(view(2, "futaber", 1), view(1, "futaber", 0), view(9, "futaber", 2)))
        assertEquals(listOf(compatTabKey(threadUrl(1)), compatTabKey(threadUrl(2))), store.loadTabViews("futaber").map { it.tabKey })
        store.replaceTabViews("ftutter", listOf(view(3, "ftutter", 0)))
        store.replaceTabViews("futaber", listOf(view(3, "futaber", 0)))
        assertEquals(listOf(compatTabKey(threadUrl(3))), store.loadTabViews("futaber").map { it.tabKey })
        assertEquals(1, store.loadTabViews("ftutter").size)
        store.closeTabs(setOf(compatTabKey(threadUrl(3))), nowEpochMillis = 10L)
        assertTrue(store.loadTabViews("futaber").isEmpty())
        assertTrue(store.loadTabViews("ftutter").isEmpty())
    }

    @Test
    fun addTabsIfAbsentKeepsExistingTabsAndTheSelectedOne() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        fun threadUrl(no: Int) = "${boardUrl}res/$no.htm"
        fun tab(no: Int, board: String = compatBoardKey(boardUrl), title: String = "スレ$no") = ClassicTab(
            compatTabKey(threadUrl(no)), threadUrl(no), threadUrl(no), board, "板", "$no", title,
            replyCount = 1, insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L
        )
        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        store.importModernBoards(listOf(BoardSummary("m", "板", "", boardUrl, "")))
        store.openTab(tab(1))
        val selected = store.workspace.first().activeTabKey
        val added = store.addTabsIfAbsent(listOf(tab(1, title = "上書き"), tab(2), tab(3, board = "no-such-board")))
        assertEquals(1, added)
        val tabs = store.tabs.first()
        assertEquals(setOf("1", "2"), tabs.map { it.threadNo }.toSet())
        assertEquals("スレ1", tabs.single { it.threadNo == "1" }.title)
        assertEquals(selected, store.workspace.first().activeTabKey)
    }

    @Test
    fun version14SchemaExport_matchesCurrentStatementsAndFreshDatabase() = runBlocking {
        val exportedStatements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/14.sql")
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        val expectedStatements = ClassicDatabaseSchema.createStatements +
            ClassicDatabaseSchema.initialWorkspaceStatement +
            "PRAGMA user_version=14"
        assertEquals(expectedStatements, exportedStatements)

        val production = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = production
        production.initialize()
        production.closeForTest()
        openStore = null

        val exportedDatabaseName = "${databaseName.removeSuffix(".db")}_export.db"
        extraDatabaseName = exportedDatabaseName
        context.openOrCreateDatabase(exportedDatabaseName, Context.MODE_PRIVATE, null).use { db ->
            exportedStatements.forEach(db::execSQL)
            assertEquals(14, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_workspace WHERE singleton_id=1"))
        }
        // 12-S1: a new file is made at 14 by today's helper and taken to 15 before Room opens it (design part 2,
        // 1-2), so the file the app makes new is compared with 14.sql taken the same way to 15.
        val exported = AndroidCompatibilityStore(context, databaseName = exportedDatabaseName)
        openStore = exported
        exported.initialize()
        exported.closeForTest()
        openStore = null

        val productionSignature = SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use(SQLiteDatabase::schemaSignature)
        val exportedSignature = SQLiteDatabase.openDatabase(
            context.getDatabasePath(exportedDatabaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_workspace WHERE singleton_id=1"))
            db.schemaSignature()
        }
        assertEquals(productionSignature, exportedSignature)
    }

    @Test
    fun version7To8_addsDurableHistoryTombstones() = runBlocking {
        val version7Statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/7.sql")
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            version7Statements.forEach(db::execSQL)
            assertEquals(7, db.version)
        }

        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(
                1,
                db.scalarInt(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='compat_history_tombstone'"
                )
            )
        }
    }

    @Test
    fun version8To9_addsPerBoardNonPriorityVisibilityAndPersistsIt() = runBlocking {
        val version8Statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/8.sql")
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            version8Statements.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) " +
                    "VALUES('may-b','二次元裏','https://may.2chan.net/b/','https://may.2chan.net/b/',0)"
            )
            db.execSQL(
                "INSERT INTO compat_catalog_preference(" +
                    "board_key,sort_mode,layout_mode,reply_priority_enabled,few_replies_delay" +
                    ") VALUES('may-b','CATALOG','GRID',0,5)"
            )
            assertEquals(8, db.version)
        }

        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()

        assertEquals(FutachaDatabase.VERSION, context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { it.version })
        val migrated = store.loadCatalogPreference("may-b")
        assertEquals(false, migrated.replyPriorityEnabled)
        assertEquals(true, migrated.showNonPriority)
        assertEquals(5, migrated.fewRepliesDelay)

        store.saveCatalogPreference(
            ClassicCatalogPreference(
                boardKey = "may-b",
                replyPriorityEnabled = true,
                showNonPriority = false,
                fewRepliesDelay = 9
            )
        )
        val saved = store.loadCatalogPreference("may-b")
        assertEquals(true, saved.replyPriorityEnabled)
        assertEquals(false, saved.showNonPriority)
        assertEquals(9, saved.fewRepliesDelay)
    }

    /**
     * Design part 2, 2-4 (the owner's decision, chapter 3 item 18 A). Until 12-S1 a newer build's additive schema was
     * accepted as 14 (the data kept, the newer version recorded so a re-upgrade skipped its migrations). Version 15 is
     * Room's now: a version-15, 16 or 17 file this build's migration did not make stops the open (the stop screen), and
     * so does 18 and up; the file is left exactly as it was in both cases. acceptCompatibilityDatabaseDowngrade keeps its own
     * unit test (CompatibilityDatabaseDowngradeTest); CompatibilityDatabaseOpenSourceTest checks the app never calls it.
     */
    @Test
    fun newerAdditiveSchema_stopsAndIsLeftAsItWas() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val threadUrl = "${boardUrl}res/88.htm"
        listOf(15, 16, 17, 18).forEach { version ->
            val name = "${databaseName.removeSuffix(".db")}_v$version.db"
            context.deleteDatabase(name)
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                ClassicDatabaseSchema.createStatements.forEach(db::execSQL)
                db.execSQL(ClassicDatabaseSchema.initialWorkspaceStatement)
                // What a newer build may add: a column with a default and a new table.
                db.execSQL("ALTER TABLE compat_tab ADD COLUMN future_flag INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE compat_future(id TEXT PRIMARY KEY NOT NULL)")
                db.execSQL("INSERT INTO compat_board VALUES(?, ?, ?, ?, ?)", arrayOf<Any?>("may-b", "虹裏", boardUrl, boardUrl, 0))
                db.execSQL(
                    "INSERT INTO compat_tab(tab_key, canonical_url, original_url, board_key, board_name, thread_no, title, " +
                        "thumbnail_url, reply_count, checked_reply_count, is_dead, is_isolated, is_exploded, is_old, favorite, " +
                        "inserted_at, content_updated_at, scroll_anchor_json, snapshot_revision) " +
                        "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>("tab88", threadUrl, threadUrl, "may-b", "虹裏", "88", "newer", null, 3, 1, 0, 0, 0, 0, 1, 10L, 20L, "{}", 0L)
                )
                db.version = version
            }
            val file = context.getDatabasePath(name)
            val bytes = file.readBytes()
            try {
                val store = AndroidCompatibilityStore(context, databaseName = name)
                val failure = runCatching { store.initialize() }.exceptionOrNull()
                assertTrue("v$version: $failure", failure is CompatDatabaseStoppedException)
                assertTrue("v$version: the loading failure is reported", store.loadFailed.value)
                val status = CompatDatabases.status(context, name).value
                assertTrue("v$version: $status", status is CompatDatabases.Status.Stopped)
                assertEquals(null, (status as CompatDatabases.Status.Stopped).setAsidePath)
                store.closeForTest()
                assertTrue("v$version: the file is left as it was", bytes.contentEquals(file.readBytes()))
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    assertEquals(version, db.version)
                    assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_tab WHERE tab_key='tab88'"))
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    /**
     * Design part 2, 2-4 (chapter 3 item 18 A). Until 12-S1 an incompatible newer file was set aside under a
     * `.newer-v<N>-` name and an empty database opened in its place. Now 18 and up is not touched at all: the open
     * stops (the stop screen), nothing is set aside, and no empty database replaces it.
     */
    @Test
    fun incompatibleNewerSchema_stopsAndLeavesTheFileUntouched() = runBlocking {
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            ClassicDatabaseSchema.createStatements.forEach(db::execSQL)
            db.execSQL(ClassicDatabaseSchema.initialWorkspaceStatement)
            db.execSQL("DROP TABLE compat_watch_rule")
            db.version = 18
        }
        val databaseFile = context.getDatabasePath(databaseName)
        val bytes = databaseFile.readBytes()
        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        val failure = runCatching { store.initialize() }.exceptionOrNull()
        assertTrue("$failure", failure is CompatDatabaseStoppedException)
        val status = CompatDatabases.status(context, databaseName).value
        assertTrue("$status", status is CompatDatabases.Status.Stopped)
        assertEquals(null, (status as CompatDatabases.Status.Stopped).setAsidePath)
        store.closeForTest()
        openStore = null
        assertTrue("the file is left as it was", bytes.contentEquals(databaseFile.readBytes()))
        assertEquals(
            emptyList<String>(),
            databaseFile.parentFile!!.list().orEmpty().filter { it.startsWith("${databaseFile.name}.newer-v") }
        )
        SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(18, db.version)
            assertEquals(0, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE name='compat_watch_rule'"))
        }
    }

    /**
     * Design part 2, 2-4 (no test before: Android's default handler deleted a corrupt file). A corrupt file is set
     * aside, never deleted, no empty database is left at its path, and the open stops (the stop screen).
     */
    @Test
    fun corruptFile_isSetAsideAndStopsWithoutAnEmptyDatabaseInItsPlace() = runBlocking {
        val garbage = ByteArray(8192) { (it * 31 + 7).toByte() }
        val databaseFile = context.getDatabasePath(databaseName).also { it.parentFile!!.mkdirs(); it.writeBytes(garbage) }
        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        val failure = runCatching { store.initialize() }.exceptionOrNull()
        assertTrue("$failure", failure is CompatDatabaseStoppedException)
        val setAside = (failure as CompatDatabaseStoppedException).setAside
        assertNotNull(setAside)
        try {
            assertTrue(garbage.contentEquals(setAside!!.readBytes()))
            assertTrue("no database at the original path", !databaseFile.exists())
            val status = CompatDatabases.status(context, databaseName).value
            assertTrue("$status", status is CompatDatabases.Status.Stopped)
            assertEquals(setAside.path, (status as CompatDatabases.Status.Stopped).setAsidePath)
            store.closeForTest()
            openStore = null
            assertTrue("still nothing at the original path", !databaseFile.exists())
        } finally {
            setAside?.delete()
        }
    }

    @Test
    fun closedStoreRejectsLateReadWithoutReopeningDatabase() = runBlocking {
        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        store.closeForTest()
        openStore = null

        var wasCancelled = false
        try {
            store.loadPreference("late.read")
        } catch (_: CancellationException) {
            wasCancelled = true
        }
        assertTrue(wasCancelled)
    }

    @Test
    fun version6To7_detachesThreadCacheAndKeepsRowsAfterTabClose() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        val tabUrl = "${boardUrl}res/777.htm"
        val tabKey = compatTabKey(tabUrl)
        val version6Statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/6.sql")
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            version6Statements.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(boardKey, "mayb", boardUrl, boardUrl, 0)
            )
            db.execSQL(
                """INSERT INTO compat_tab(
                    tab_key,canonical_url,original_url,board_key,board_name,thread_no,title,thumbnail_url,
                    reply_count,checked_reply_count,is_dead,is_isolated,is_exploded,is_old,favorite,inserted_at,
                    content_updated_at,scroll_anchor_json,snapshot_revision
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""".trimIndent(),
                arrayOf<Any?>(
                    tabKey, tabUrl, tabUrl, boardKey, "mayb", "777", "cached thread", null,
                    3, 0, 0, 0, 0, 0, 0, 1L, 2L,
                    "{\"postNo\":null,\"offsetPx\":0,\"fallbackIndex\":0,\"snapshotRevision\":4}", 4L
                )
            )
            db.execSQL(
                "INSERT INTO compat_thread_snapshot(tab_key,revision,fetched_at,board_title,expires_label,deleted_notice) VALUES(?,?,?,?,?,?)",
                arrayOf<Any?>(tabKey, 4L, 10L, "mayb", null, null)
            )
            db.execSQL(
                "INSERT INTO compat_post(tab_key,revision,position,post_json) VALUES(?,?,?,?)",
                arrayOf<Any?>(tabKey, 4L, 0, "{\"postNo\":\"1\"}")
            )
            db.execSQL(
                "INSERT INTO compat_reply_draft(tab_key,name,email,subject,comment,attachment_uri,delete_key,updated_at) VALUES(?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(tabKey, "", "", "", "draft", null, "", 1L)
            )
            assertEquals(6, db.version)
        }

        val store = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = store
        store.initialize()
        val closed = store.closeTabs(setOf(tabKey), nowEpochMillis = 100L)
        assertNotNull(closed)
        store.closeForTest()
        openStore = null

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_thread_snapshot WHERE tab_key='$tabKey'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_post WHERE tab_key='$tabKey'"))
            assertEquals(0, db.scalarInt("SELECT COUNT(*) FROM compat_reply_draft WHERE tab_key='$tabKey'"))
            assertEquals(0, db.foreignKeyViolationCount())
        }
    }

    @Test
    fun version1To2_statementFailureRollsBackAndCanRetryWithoutLosingData() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            versionOneStatements().forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(boardKey, "mayb", boardUrl, boardUrl, 0)
            )
            // The first migration statement can succeed, but the second CREATE INDEX
            // must fail because an object of a different type already owns its name.
            db.execSQL("CREATE TABLE compat_closed_batch_expires_idx(blocker INTEGER)")
        }

        val failing = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = failing
        val migrationFailure = runCatching { failing.initialize() }.exceptionOrNull()
        assertNotNull(migrationFailure)
        failing.closeForTest()
        openStore = null

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        ).use { db ->
            assertEquals(1, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_board WHERE board_key='$boardKey'"))
            assertEquals(0, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='compat_closed_batch'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='compat_closed_batch_expires_idx'"))
            db.execSQL("DROP TABLE compat_closed_batch_expires_idx")
        }

        val retry = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = retry
        retry.initialize()
        assertEquals(listOf(boardKey), retry.boards.first().map { it.key })
        retry.closeForTest()
        openStore = null

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='compat_closed_batch'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='compat_closed_batch_expires_idx'"))
            assertEquals(0, db.foreignKeyViolationCount())
        }
    }

    @Test
    fun version1To2_preservesRowsRepairsCanonicalDuplicateAndCreatesClosedBatchSchema() = runBlocking {
        val canonicalBoardUrl = "https://may.2chan.net/b/"
        val canonicalBoardKey = compatBoardKey(canonicalBoardUrl)
        val currentTabUrl = "https://may.2chan.net/b/res/100.htm"
        val currentTabKey = compatTabKey(currentTabUrl)
        val currentHistoryUrl = "https://may.2chan.net/b/res/101.htm"

        val legacyBoardKey = "legacy-futaba-php-board"
        val legacyBoardUrl = "https://may.2chan.net/b/futaba.php"
        val legacyTabUrl = "https://may.2chan.net/b/res/200.htm"
        val legacyTabKey = compatTabKey(legacyTabUrl)
        val legacyHistoryUrl = "https://may.2chan.net/b/res/201.htm"
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            versionOneStatements().forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(canonicalBoardKey, "mayb", canonicalBoardUrl, canonicalBoardUrl, 0)
            )
            db.execSQL(
                """INSERT INTO compat_tab(
                    tab_key,canonical_url,original_url,board_key,board_name,thread_no,title,thumbnail_url,
                    reply_count,checked_reply_count,is_dead,is_isolated,is_exploded,is_old,favorite,inserted_at,
                    content_updated_at,scroll_anchor_json,snapshot_revision
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""".trimIndent(),
                arrayOf<Any?>(
                    currentTabKey, currentTabUrl, currentTabUrl, canonicalBoardKey, "mayb", "100", "current tab", null,
                    0, 0, 0, 0, 0, 0, 0, 100L, 200L,
                    "{\"postNo\":null,\"offsetPx\":0,\"fallbackIndex\":0,\"snapshotRevision\":0}", 0L
                )
            )
            db.execSQL(
                """INSERT INTO compat_history(
                    canonical_url,original_url,board_key,board_name,thread_no,title,thumbnail_url,reply_count,
                    content_updated_at,scroll_anchor_json
                ) VALUES(?,?,?,?,?,?,?,?,?,?)""".trimIndent(),
                arrayOf<Any?>(
                    currentHistoryUrl, currentHistoryUrl, canonicalBoardKey, "mayb", "101", "current history", null,
                    0, 201L, "{\"postNo\":null,\"offsetPx\":0,\"fallbackIndex\":0,\"snapshotRevision\":0}"
                )
            )
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(legacyBoardKey, "legacy mayb", legacyBoardUrl, legacyBoardUrl, 1)
            )
            db.execSQL(
                """INSERT INTO compat_tab(
                    tab_key,canonical_url,original_url,board_key,board_name,thread_no,title,thumbnail_url,
                    reply_count,checked_reply_count,is_dead,is_isolated,is_exploded,is_old,favorite,inserted_at,
                    content_updated_at,scroll_anchor_json,snapshot_revision
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""".trimIndent(),
                arrayOf<Any?>(
                    legacyTabKey, legacyTabUrl, legacyTabUrl, legacyBoardKey, "legacy mayb", "200", "legacy tab", null,
                    2, 1, 0, 0, 0, 0, 0, 300L, 400L,
                    "{\"postNo\":null,\"offsetPx\":0,\"fallbackIndex\":0,\"snapshotRevision\":0}", 0L
                )
            )
            db.execSQL(
                """INSERT INTO compat_history(
                    canonical_url,original_url,board_key,board_name,thread_no,title,thumbnail_url,reply_count,
                    content_updated_at,scroll_anchor_json
                ) VALUES(?,?,?,?,?,?,?,?,?,?)""".trimIndent(),
                arrayOf<Any?>(
                    legacyHistoryUrl, legacyHistoryUrl, legacyBoardKey, "legacy mayb", "201", "legacy history", null,
                    3, 401L, "{\"postNo\":null,\"offsetPx\":0,\"fallbackIndex\":0,\"snapshotRevision\":0}"
                )
            )
        }

        val migrated = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = migrated
        migrated.initialize()

        val boards = migrated.boards.first()
        val tabs = migrated.tabs.first()
        val history = migrated.history.first()
        assertEquals(listOf(canonicalBoardKey), boards.map { it.key })
        assertEquals(setOf(currentTabKey, legacyTabKey), tabs.map { it.key }.toSet())
        assertTrue(tabs.all { it.boardKey == canonicalBoardKey })
        assertEquals(setOf(currentHistoryUrl, legacyHistoryUrl), history.map { it.canonicalUrl }.toSet())
        assertTrue(history.all { it.boardKey == canonicalBoardKey })

        val closeTime = System.currentTimeMillis()
        val closed = migrated.closeTabs(setOf(legacyTabKey), nowEpochMillis = closeTime)
        assertNotNull(closed)
        assertEquals(legacyTabKey, migrated.loadPendingClosedTabs(closeTime + 1L)?.tabs?.single()?.tab?.key)

        migrated.closeForTest()
        openStore = null
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='compat_closed_batch'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='compat_closed_batch_expires_idx'"))
            assertEquals(0, db.foreignKeyViolationCount())
        }
    }

    @Test
    fun version2To3_preservesExistingRowsAndAddsIndependentBuildDraft() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        val version2Statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/2.sql")
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            version2Statements.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(boardKey, "mayb", boardUrl, boardUrl, 0)
            )
            assertEquals(2, db.version)
        }

        val migrated = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = migrated
        migrated.initialize()
        val draft = ClassicBuildDraft(
            boardKey = boardKey,
            subject = "独立したスレ立て",
            comment = "本文",
            deleteKey = "delete",
            updatedAtEpochMillis = 123L
        )
        migrated.saveBuildDraft(draft)
        assertEquals(draft, migrated.loadBuildDraft(boardKey))
        assertEquals(listOf(boardKey), migrated.boards.first().map { it.key })
        migrated.closeForTest()
        openStore = null

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_build_draft WHERE board_key='$boardKey'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='archive_report_outbox'"))
            assertEquals(0, db.foreignKeyViolationCount())
        }
    }

    @Test
    fun version3To4_statementFailureRollsBackThenPreservesRowsAndCreatesOutbox() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        val version3Statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/3.sql")
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            version3Statements.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(boardKey, "mayb", boardUrl, boardUrl, 0)
            )
            // migration3To4 creates the table first, then this index. Occupying the
            // index name with a table verifies the complete SQLite transaction rollback.
            db.execSQL("CREATE TABLE idx_archive_report_outbox_due(blocker INTEGER)")
            assertEquals(3, db.version)
        }

        val failing = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = failing
        assertNotNull(runCatching { failing.initialize() }.exceptionOrNull())
        failing.closeForTest()
        openStore = null

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        ).use { db ->
            assertEquals(3, db.version)
            assertEquals(0, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='archive_report_outbox'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_board WHERE board_key='$boardKey'"))
            db.execSQL("DROP TABLE idx_archive_report_outbox_due")
        }

        val migrated = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = migrated
        migrated.initialize()
        assertEquals(listOf(boardKey), migrated.boards.first().map { it.key })
        val queued = migrated.noteViewed("https://may.2chan.net/b/res/123.htm", 1_000L)
        assertTrue(queued.inserted)
        assertEquals(1, migrated.archiveReportOutboxStats().total)
        migrated.closeForTest()
        openStore = null

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM archive_report_outbox"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_archive_report_outbox_due'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_archive_report_outbox_batch'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_archive_report_outbox_expiry'"))
            assertEquals(0, db.foreignKeyViolationCount())
        }
    }

    @Test
    fun version4To6_statementFailureRollsBackThenCreatesDroppedCatalogSchema() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        val version4Statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/4.sql")
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            version4Statements.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(boardKey, "mayb", boardUrl, boardUrl, 0)
            )
            db.execSQL("CREATE TABLE compat_catalog_dropped_recent_idx(blocker INTEGER)")
            assertEquals(4, db.version)
        }

        val failing = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = failing
        assertNotNull(runCatching { failing.initialize() }.exceptionOrNull())
        failing.closeForTest()
        openStore = null
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        ).use { db ->
            assertEquals(4, db.version)
            assertEquals(0, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='compat_catalog_dropped'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_board WHERE board_key='$boardKey'"))
            db.execSQL("DROP TABLE compat_catalog_dropped_recent_idx")
        }

        val migrated = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = migrated
        migrated.initialize()
        fun item(id: String) = CatalogItem(
            id = id,
            threadUrl = "${boardUrl}res/$id.htm",
            title = id,
            thumbnailUrl = null,
            fullImageUrl = null,
            replyCount = 0
        )
        assertTrue(
            migrated.saveCatalogSnapshot(
                ClassicCatalogSnapshot(boardKey, ClassicCatalogSort.CATALOG, 1L, 1_000L, listOf(item("1"))),
                dropped = CatalogDroppedTracking.On(requestedThreadCount = 1, probedGoneThreadIds = emptySet())
            ).isSaved()
        )
        assertTrue(
            migrated.saveCatalogSnapshot(
                ClassicCatalogSnapshot(boardKey, ClassicCatalogSort.CATALOG, 2L, 2_000L, listOf(item("2"))),
                dropped = CatalogDroppedTracking.On(requestedThreadCount = 2, probedGoneThreadIds = emptySet())
            ).isSaved()
        )
        assertEquals("1", migrated.loadDroppedCatalogItems(boardKey).single().item.id)
        migrated.closeForTest()
        openStore = null

        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_catalog_dropped"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='compat_catalog_dropped_recent_idx'"))
            assertEquals(0, db.foreignKeyViolationCount())
        }
    }

    @Test
    fun version5To6_classificationMigrationRollsBackAndBackfillsExistingRows() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        val version5Statements = InstrumentationRegistry.getInstrumentation().context.assets
            .open("compatibility-schema/5.sql")
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("--") }
                    .map { it.removeSuffix(";") }
                    .toList()
            }
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            version5Statements.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO compat_board(board_key,name,canonical_url,original_url,sort_order) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(boardKey, "mayb", boardUrl, boardUrl, 0)
            )
            db.execSQL(
                "INSERT INTO compat_catalog_dropped(board_key,thread_id,item_json,dropped_at) VALUES(?,?,?,?)",
                arrayOf<Any?>(boardKey, "123", "{}", 12_345L)
            )
            // migration5To6 first adds last_seen_at, then creates this index. A table
            // occupying its name proves SQLiteOpenHelper rolls the preceding ALTER back.
            db.execSQL("CREATE TABLE compat_catalog_dropped_class_idx(blocker INTEGER)")
            assertEquals(5, db.version)
        }

        val failing = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = failing
        assertNotNull(runCatching { failing.initialize() }.exceptionOrNull())
        failing.closeForTest()
        openStore = null
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        ).use { db ->
            assertEquals(5, db.version)
            assertEquals(0, db.scalarInt("SELECT COUNT(*) FROM pragma_table_info('compat_catalog_dropped') WHERE name='last_seen_at'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_catalog_dropped WHERE thread_id='123'"))
            db.execSQL("DROP TABLE compat_catalog_dropped_class_idx")
        }

        val migrated = AndroidCompatibilityStore(context, databaseName = databaseName)
        openStore = migrated
        migrated.initialize()
        migrated.closeForTest()
        openStore = null
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(databaseName).absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            assertEquals(FutachaDatabase.VERSION, db.version)
            assertEquals(3, db.scalarInt("SELECT COUNT(*) FROM pragma_table_info('compat_catalog_dropped') WHERE name IN ('last_seen_at','drop_class','inserted_at')"))
            assertEquals(12_345, db.scalarInt("SELECT last_seen_at FROM compat_catalog_dropped WHERE thread_id='123'"))
            assertEquals(12_345, db.scalarInt("SELECT inserted_at FROM compat_catalog_dropped WHERE thread_id='123'"))
            assertEquals(1, db.scalarInt("SELECT COUNT(*) FROM compat_catalog_dropped WHERE thread_id='123' AND drop_class='DIE'"))
            assertEquals(0, db.foreignKeyViolationCount())
        }
    }
}

private fun SQLiteDatabase.scalarInt(sql: String): Int = rawQuery(sql, null).use { cursor ->
    check(cursor.moveToFirst()) { "No scalar row for $sql" }
    cursor.getInt(0)
}

/**
 * Use the PRAGMA form instead of the `pragma_foreign_key_check` table-valued
 * function.  The latter is only available in newer SQLite versions and is
 * absent from the SQLite bundled with Android 8 (API 26), which is still a
 * supported minSdk test target.
 */
private fun SQLiteDatabase.foreignKeyViolationCount(): Int = rawQuery(
    "PRAGMA foreign_key_check",
    null
).use { cursor ->
    var count = 0
    while (cursor.moveToNext()) count += 1
    count
}

private fun versionOneStatements(): List<String> =
    InstrumentationRegistry.getInstrumentation().context.assets
        .open("compatibility-schema/1.sql")
        .bufferedReader()
        .useLines { lines ->
            lines.map(String::trim)
                .filter { it.isNotEmpty() && !it.startsWith("--") }
                .map { it.removeSuffix(";") }
                .toList()
        }

private fun SQLiteDatabase.schemaSignature(): List<String> = rawQuery(
    "SELECT type,name,sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY type,name",
    null
).use { cursor ->
    buildList {
        while (cursor.moveToNext()) {
            add(
                listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2).normalizedSql())
                    .joinToString("|")
            )
        }
    }
}

private fun String.normalizedSql(): String = trim()
    .replace(Regex("\\s+"), " ")
    .replace(" IF NOT EXISTS ", " ", ignoreCase = true)

/** Notes [url] as a view with the archive reports' switch on: the switch is turned on (when not yet) and its ticket taken. */
private suspend fun com.valoser.futacha.shared.classic.ClassicStore.noteViewed(
    url: String,
    nowEpochMillis: Long,
): com.valoser.futacha.shared.classic.ArchiveReportEnqueueResult {
    val key = com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
    if (loadPreference(key) != "ON") savePreference(key, "ON")
    return enqueueArchiveReport(url, nowEpochMillis, checkNotNull(archiveReportTicket()))
}
