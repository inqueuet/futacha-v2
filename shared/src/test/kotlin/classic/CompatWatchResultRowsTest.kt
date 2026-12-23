package com.valoser.futacha.shared.classic

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.ClassicWatchResultRows
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.history.CheckpointStop
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.state.room.rowset.RowSetTables
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S4 (design part 2, 5-2 and 5-3): the patrol results move from the preference rows `compat.watcher.result.<slot>`
 * into watch_result once (room_import's mark, compared inside the transaction, rolled back on a difference), and the
 * store shows the same preferences afterwards - to the screens, to the watcher repository and to both backup files,
 * byte for byte, also when ordinary settings, the results and the temporary rows reach the backup's 4,096 rows.
 *
 * "Before" is a store on today's helper at 14 (the results as rows); "after" the same file opened on Room at 15.
 */
@RunWith(RobolectricTestRunner::class)
class CompatWatchResultRowsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val names = mutableListOf<String>()
    private val board = ClassicBoard("may-b", "虹裏", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0)

    @BeforeTest fun clear() = RowSetImportStatus.clearForTest()

    @AfterTest fun reset() {
        RowSetImportStatus.clearForTest()
        names.forEach(context::deleteDatabase)
    }

    private fun name(label: String): String = "watch-rows-$label.db".also { context.deleteDatabase(it); names += it }

    private fun store(name: String, helper: Boolean) =
        AndroidCompatibilityStore(context, null, name, { NOW }).also { it.openWithHelperForTest = helper }

    private fun match(id: Int, now: Long = NOW - 1_000L * id, keyword: String = "猫") = ClassicWatchMatch(
        ClassicHistoryEntry("https://may.2chan.net/b/res/$id.htm", "https://may.2chan.net/b/res/$id.htm",
            board.key, board.name, "$id", "猫 $id", replyCount = id, contentUpdatedAtEpochMillis = now),
        isNew = false, words = listOf(keyword)
    )

    private suspend fun seed(store: AndroidCompatibilityStore) {
        store.ensureInitialized()
        store.savePreferences(mapOf(
            "compat.catalog.catalogThreadSize" to "300",
            CLASSIC_WATCH_WORDS_PREFERENCE_KEY to "猫\n犬",
            "compat.ownpost.compat_tab_1.11" to "1",
            "compat.catalog.lastFetchThreadCount.may-b" to "40",
        ))
        val watcher = ClassicWatcherRepository(store)
        watcher.saveRules(listOf(ClassicWatchRule("猫", board.key), ClassicWatchRule("犬", enabled = false)))
        watcher.recordAll((1..12).map { match(it) })
        watcher.deleteShown(match(3).history.canonicalUrl, shownAt = NOW)
    }

    private suspend fun <T> onDatabase(name: String, block: (com.valoser.futacha.shared.state.classicstore.ClassicSql) -> T): T {
        val lease = CompatDatabases.acquire(context, name, forceHelper = false)
        try {
            return block(lease.database.writeSql())
        } finally {
            lease.release()
        }
    }

    private suspend fun count(name: String, sql: String, vararg args: String): Long = onDatabase(name) { db ->
        db.rawQuery(sql, args).use { it.moveToFirst(); it.getLong(0) }
    }

    private suspend fun slotRows(name: String) = count(name, "SELECT COUNT(*) FROM compat_preference WHERE key GLOB 'compat.watcher.result.*'")
    private suspend fun tableRows(name: String) = count(name, "SELECT COUNT(*) FROM ${RowSetTables.WATCH_RESULT}")
    private suspend fun marks(name: String) = count(name, "SELECT COUNT(*) FROM room_import WHERE source=?", RowSetTables.SOURCE_WATCH_RESULT)

    private suspend fun AndroidCompatibilityStore.snapshot(): Snapshot {
        ensureInitialized()
        val exported = exportSettingsBackup()
        return Snapshot(
            preferences = preferences.first().entries.map { it.key to it.value },
            shown = ClassicWatcherRepository(this).load(NOW),
            settingsFile = encodeCompatSettingsBackup(decodeCompatSettingsBackup(exported).settingsOnly()),
            watchNgFile = encodeCompatWatchNgBackup(decodeCompatSettingsBackup(exported)),
        )
    }

    private data class Snapshot(
        val preferences: List<Pair<String, String>>,
        val shown: List<ClassicWatchResult>,
        val settingsFile: String,
        val watchNgFile: String,
    )

    /** Seeds [name] on today's helper, takes its snapshot, closes it; then opens it on Room (the move) and returns both. */
    private suspend fun beforeAndAfter(name: String, seedWith: suspend (AndroidCompatibilityStore) -> Unit): Pair<Snapshot, Snapshot> {
        val before = store(name, helper = true)
        seedWith(before)
        val expected = before.snapshot()
        before.closeForTest()
        val after = store(name, helper = false)
        val actual = after.snapshot()
        after.closeForTest()
        return expected to actual
    }

    @Test fun theResultsMoveOnceAndTheStoreShowsTheSame() = runBlocking {
        val name = name("move")
        val (expected, actual) = beforeAndAfter(name) { seed(it) }
        assertEquals(expected, actual)
        assertEquals(12, expected.shown.size + 1, "eleven shown, one deleted (kept as a dated record)")
        assertEquals(0L, slotRows(name))
        assertEquals(12L, tableRows(name))
        assertEquals(1L, marks(name))
        assertEquals(12L, count(name, "SELECT rows FROM room_import WHERE source=?", RowSetTables.SOURCE_WATCH_RESULT))
        // A second opening does not import again.
        val again = store(name, helper = false)
        assertEquals(actual, again.snapshot())
        again.closeForTest()
        assertEquals(1L, marks(name))
        assertNull(RowSetImportStatus.failure.value)
    }

    @Test fun writesAfterTheMoveGoToTheTableAndActAsOnTheRows() = runBlocking {
        suspend fun play(store: AndroidCompatibilityStore) {
            val watcher = ClassicWatcherRepository(store)
            watcher.recordAll(listOf(match(20), match(4, now = NOW)))
            watcher.deleteShown(match(5).history.canonicalUrl, shownAt = NOW)
            watcher.markCheckedAll(mapOf(watcher.load(NOW).first() to com.valoser.futacha.shared.model.ThreadPresence.GONE), NOW)
            // A row expired seven days after its first detection is deleted by the next load.
            watcher.recordAll(listOf(match(30, now = NOW - CLASSIC_WATCH_RETENTION_MILLIS - 10)))
            watcher.load(NOW)
        }
        val rows = name("writes-rows")
        val onRows = store(rows, helper = true)
        seed(onRows)
        play(onRows)
        val expected = onRows.snapshot()
        onRows.closeForTest()

        val table = name("writes-table")
        val seeding = store(table, helper = true)
        seed(seeding)
        seeding.closeForTest()
        val onTable = store(table, helper = false)
        onTable.ensureInitialized()
        play(onTable)
        assertEquals(expected, onTable.snapshot())
        onTable.closeForTest()
        assertEquals(0L, slotRows(table))
        assertEquals(expected.preferences.count { it.first.startsWith(ClassicWatchResultRows.PREFIX) }.toLong(), tableRows(table))
    }

    @Test fun keysThatAreNotASlotStayPreferenceRows() = runBlocking {
        val name = name("odd")
        val (expected, actual) = beforeAndAfter(name) { store ->
            seed(store)
            store.savePreferences(mapOf("compat.watcher.result.abc" to "x", "compat.watcher.result.500" to "y", "compat.watcher.result.07" to "z"))
        }
        assertEquals(expected, actual)
        assertEquals(3L, slotRows(name))
        assertEquals(12L, tableRows(name))
    }

    @Test fun killedInsideTheImportNothingIsWrittenAndTheNextStartImports() = runBlocking {
        val name = name("kill-inside")
        val before = store(name, helper = true)
        seed(before)
        val expected = before.snapshot()
        before.closeForTest()
        val killed = store(name, helper = false)
        killed.watchResultImportCheckpointForTest = { point, _ -> if (point == ClassicWatchResultRows.Point.INSIDE_IMPORT) throw CheckpointStop("killed") }
        assertFailsWith<CheckpointStop> { killed.ensureInitialized() }
        killed.closeForTest()
        assertEquals(0L, marks(name))
        assertEquals(12L, slotRows(name))
        assertEquals(0L, tableRows(name))
        val next = store(name, helper = false)
        assertEquals(expected, next.snapshot())
        next.closeForTest()
        assertEquals(1L, marks(name))
        assertEquals(0L, slotRows(name))
    }

    @Test fun killedAfterTheImportTheNextStartUsesTheTable() = runBlocking {
        val name = name("kill-after")
        val before = store(name, helper = true)
        seed(before)
        val expected = before.snapshot()
        before.closeForTest()
        val killed = store(name, helper = false)
        killed.watchResultImportCheckpointForTest = { point, _ -> if (point == ClassicWatchResultRows.Point.IMPORTED) throw CheckpointStop("killed") }
        assertFailsWith<CheckpointStop> { killed.ensureInitialized() }
        killed.closeForTest()
        assertEquals(1L, marks(name))
        assertEquals(0L, slotRows(name))
        val next = store(name, helper = false)
        assertEquals(expected, next.snapshot())
        next.closeForTest()
        assertEquals(12L, tableRows(name))
    }

    @Test fun aDifferenceRollsTheImportBackAndIsCounted() = runBlocking {
        val name = name("difference")
        val before = store(name, helper = true)
        seed(before)
        val expected = before.snapshot()
        before.closeForTest()
        val differing = store(name, helper = false)
        differing.watchResultImportCheckpointForTest = { point, sql ->
            if (point == ClassicWatchResultRows.Point.INSIDE_IMPORT) sql.execSQL("INSERT INTO watch_result(slot, payload) VALUES(499, '{}')")
        }
        assertEquals(expected, differing.snapshot(), "the store keeps the rows and shows the same")
        differing.closeForTest()
        assertEquals(0L, marks(name))
        assertEquals(12L, slotRows(name))
        assertEquals(0L, tableRows(name))
        assertEquals(1L, count(name, "SELECT import_failures FROM ${RowSetTables.META} WHERE source=?", RowSetTables.SOURCE_WATCH_RESULT))
        assertEquals(RowSetImportStatus.Failure(1, gaveUp = false), RowSetImportStatus.failure.value)
        val next = store(name, helper = false)
        assertEquals(expected, next.snapshot())
        next.closeForTest()
        assertEquals(1L, marks(name))
        assertEquals(0L, count(name, "SELECT COUNT(*) FROM ${RowSetTables.META} WHERE source=?", RowSetTables.SOURCE_WATCH_RESULT))
    }

    @Test fun tenFailuresStopTheTriesUntilRetry() = runBlocking {
        val name = name("give-up")
        val before = store(name, helper = true)
        seed(before)
        val expected = before.snapshot()
        before.closeForTest()
        onDatabase(name) { db ->
            db.execSQL("INSERT INTO ${RowSetTables.META}(source, import_failures) VALUES(?, ?)", arrayOf<Any?>(RowSetTables.SOURCE_WATCH_RESULT, 10))
        }
        val gaveUp = store(name, helper = false)
        assertEquals(expected, gaveUp.snapshot())
        assertEquals(RowSetImportStatus.Failure(10, gaveUp = true), RowSetImportStatus.failure.value)
        assertEquals(0L, marks(name))
        assertTrue(RowSetImportStatus.retry())
        assertEquals(RowSetImportStatus.Failure(0, gaveUp = false), RowSetImportStatus.failure.value)
        gaveUp.closeForTest()
        val next = store(name, helper = false)
        assertEquals(expected, next.snapshot())
        next.closeForTest()
        assertEquals(1L, marks(name))
    }

    /** 5-3: ordinary settings + results + temporary rows past 4,096: the backup's temporary rows are those of today. */
    @Test fun theBackupFilesAreTheSameBytesWhenTheTemporaryRowsFillTheRestOf4096() = runBlocking {
        val name = name("bytes-temporary")
        val (expected, actual) = beforeAndAfter(name) { store ->
            store.ensureInitialized()
            store.savePreferences((0 until 3_000).associate { "compat.a.%04d".format(it) to "v$it" })
            store.savePreferences((0 until RowSetTables.WATCH_RESULT_SLOTS).associate { ClassicWatchResultRows.keyOf(it) to payload(it) })
            store.savePreferences((0 until 1_000).associate { "compat.ownpost.compat_tab_$it.1" to "1" })
        }
        assertEquals(expected.settingsFile, actual.settingsFile)
        assertEquals(expected.watchNgFile, actual.watchNgFile)
        assertEquals(expected, actual)
        // The case it is about: 3,000 + 500 counted, so 596 of the 1,000 temporary rows fit (1,000 if the results were not).
        val settings = decodeCompatSettingsBackup(expected.settingsFile).preferences
        assertEquals(596, settings.keys.count { it.startsWith("compat.ownpost.") })
        assertEquals(3_000, settings.keys.count { it.startsWith("compat.a.") })
        assertEquals(500L, tableRows(name))
    }

    /** 5-3: the settings themselves past 4,096 with the results in the middle of the key order: the same rows are cut. */
    @Test fun theBackupFilesAreTheSameBytesWhenTheSettingsThemselvesPass4096() = runBlocking {
        val name = name("bytes-settings")
        val (expected, actual) = beforeAndAfter(name) { store ->
            store.ensureInitialized()
            store.savePreferences((0 until 1_900).associate { "compat.a.%04d".format(it) to "v$it" })
            store.savePreferences((0 until 1_900).associate { "compat.z.%04d".format(it) to "v$it" })
            store.savePreferences((0 until RowSetTables.WATCH_RESULT_SLOTS).associate { ClassicWatchResultRows.keyOf(it) to payload(it) })
            store.savePreferences((0 until 100).associate { "compat.ownpost.compat_tab_$it.1" to "1" })
            ClassicWatcherRepository(store).saveRules(listOf(ClassicWatchRule("猫")))
        }
        assertEquals(expected.settingsFile, actual.settingsFile)
        assertEquals(expected.watchNgFile, actual.watchNgFile)
        assertEquals(expected, actual)
        val settings = decodeCompatSettingsBackup(expected.settingsFile).preferences
        assertEquals(0, settings.keys.count { it.startsWith("compat.ownpost.") })
        assertTrue(settings.keys.count { it.startsWith("compat.z.") } in 1 until 1_900, "the cut falls among compat.z.*")
    }

    /** 5-3: a backup written by an older version with result rows in it restores to the same preferences and exports. */
    @Test fun anOlderBackupWithResultRowsRestoresTheSame() = runBlocking {
        val payload = encodeCompatSettingsBackup(ClassicSettingsBackup(
            exportedAtEpochMillis = 7L,
            preferences = mapOf(
                "compat.catalog.catalogThreadSize" to "200",
                ClassicWatchResultRows.keyOf(2) to payload(2),
                ClassicWatchResultRows.keyOf(40) to payload(40),
                "compat.watcher.result.x" to "kept as a row",
            ),
        ))
        suspend fun restored(name: String, helper: Boolean): Snapshot {
            val store = store(name, helper)
            store.ensureInitialized()
            store.importSettingsBackup(payload, restoreUserSettings = true, restoreNgRules = false)
            return store.snapshot().also { store.closeForTest() }
        }
        val expected = restored(name("old-rows"), helper = true)
        val onTable = name("old-table")
        assertEquals(expected, restored(onTable, helper = false))
        assertEquals(2L, tableRows(onTable))
        assertEquals(1L, slotRows(onTable))
    }

    private fun payload(slot: Int): String =
        """{"history":{"canonicalUrl":"https://may.2chan.net/b/res/$slot.htm","originalUrl":"https://may.2chan.net/b/res/$slot.htm",""" +
            """"boardKey":"may-b","boardName":"虹裏","threadNo":"$slot","title":"題 $slot","contentUpdatedAtEpochMillis":${NOW - slot}},""" +
            """"keyword":"猫","insertedAtEpochMillis":${NOW - slot}}"""

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
