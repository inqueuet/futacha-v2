package com.valoser.futacha.shared.state.room.rowset

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.OwnPostChoice
import com.valoser.futacha.shared.state.room.compat.WatchAlertLedgerChoice
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S4 (design part 2, 1-3's table, 5-1 and 5-2): where the own-post marks and the notified ledger are kept, by the
 * source's state - DataStore / SharedPreferences while the database is at 14 or the import failed (the settings told),
 * the tables once the mark is there, nothing while the database is stopped - and the settings storage asking on its
 * first use.
 */
@RunWith(RobolectricTestRunner::class)
class RowSetChoiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preRoom = File(context.noBackupFilesDir, "pre-room-row-set-choice")
    private val aside = File(context.noBackupFilesDir, "db-aside-row-set-choice")
    private var atFourteen = false
    private val names = mutableListOf<String>()

    @BeforeTest fun clean(): Unit = runBlocking {
        OwnPostChoice.forgetForTest()
        WatchAlertLedgerChoice.forgetForTest()
        RowSetImportStatus.clearForTest()
        OwnPostChoice.movedMarker(context).delete()
        File(context.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY).deleteRecursively()
    }

    @AfterTest fun reset(): Unit = runBlocking {
        CompatDatabases.openerForTest = null
        OwnPostChoice.forgetForTest()
        WatchAlertLedgerChoice.forgetForTest()
        RowSetImportStatus.clearForTest()
        names.forEach(context::deleteDatabase)
    }

    private fun database(name: String): String {
        context.deleteDatabase(name)
        names += name
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, usableSpace = { _, _ -> Long.MAX_VALUE }, forceHelperForTest = force || atFourteen, onSetAside = onSetAside)
        }
        return name
    }

    private val value = """{"b::1":["10","11"],"b::2":["20"]}"""

    @Test fun atFourteenTheMarksStayInDataStore() = runBlocking {
        val name = database("row-set-choice-14.db")
        atFourteen = true
        val settings = FakePlatformStateStorage().apply { selfPostIdentifiersState.value = value }
        assertNull(OwnPostChoice.choose(context, OwnPostChoice.source(context, settings), name))
        val routed = OwnPostChoice.routed(context, settings, name)
        assertEquals(value, routed.selfPostIdentifiersJson.first())
        routed.updateSelfPostIdentifiersJson("""{"b::3":["30"]}""")
        assertEquals("""{"b::3":["30"]}""", settings.selfPostIdentifiersState.value)
        assertTrue(OwnPostChoice.inPlace(context))
        assertIs<SharedPreferencesWatchAlertLedgerStore>(WatchAlertLedgerChoice.choose(context, name))
        Unit
    }

    @Test fun onRoomTheMarksAreImportedAndDataStoreIsNotReadAgain() = runBlocking {
        val name = database("row-set-choice-room.db")
        val settings = FakePlatformStateStorage().apply { selfPostIdentifiersState.value = value }
        val routed = OwnPostChoice.routed(context, settings, name)
        assertEquals(value, routed.selfPostIdentifiersJson.first())
        assertEquals(OwnPostSource.EMPTY, settings.selfPostIdentifiersState.value, "the DataStore value is emptied")
        routed.updateSelfPostIdentifiersJson("""{"b::1":["10","11","12"],"b::2":["20"]}""")
        assertEquals(OwnPostSource.EMPTY, settings.selfPostIdentifiersState.value)
        val chosen = assertNotNull(OwnPostChoice.choose(context, OwnPostChoice.source(context, settings), name))
        assertSame(chosen, OwnPostChoice.choose(context, OwnPostChoice.source(context, settings), name), "every store of the process gets the same table")
        assertEquals("""{"b::1":["10","11","12"],"b::2":["20"]}""", OwnPostChoice.routed(context, settings, name).selfPostIdentifiersJson.first())
        assertTrue(!OwnPostChoice.inPlace(context))
        assertNull(RowSetImportStatus.failure.value)
        Unit
    }

    @Test fun onRoomTheNotifiedLedgerIsImported() = runBlocking {
        val name = database("row-set-choice-ledger.db")
        SharedPreferencesWatchAlertLedgerStore(context).write("100\tb::1\n200\tb::2")
        val store = WatchAlertLedgerChoice.choose(context, name)
        assertIs<RoomWatchAlertLedgerStore>(store)
        assertEquals("100\tb::1\n200\tb::2", runOffMain { store.read() })
        assertSame(store, WatchAlertLedgerChoice.choose(context, name))
        Unit
    }

    @Test fun aFailedImportLeavesTheMarksInDataStoreAndTellsTheSettings() = runBlocking {
        val name = database("row-set-choice-failed.db")
        // The compatibility store holds the database open for the whole start, as the app's does.
        val held = CompatDatabases.acquire(context, name, forceHelper = false)
        val settings = FakePlatformStateStorage().apply { selfPostIdentifiersState.value = "{broken" }
        assertNull(OwnPostChoice.choose(context, OwnPostChoice.source(context, settings), name))
        assertEquals(RowSetImportStatus.Failure(1, gaveUp = false), RowSetImportStatus.failure.value)
        assertEquals("{broken", settings.selfPostIdentifiersState.value)
        // Decided for this start: DataStore again, without trying again.
        assertNull(OwnPostChoice.choose(context, OwnPostChoice.source(context, settings), name))
        assertEquals(RowSetImportStatus.Failure(1, gaveUp = false), RowSetImportStatus.failure.value)
        held.release()
        Unit
    }

    @Test fun aStoppedDatabaseDecidesNothingAndTheWriteFails() = runBlocking {
        val name = database("row-set-choice-stopped.db")
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 18 }
        val settings = FakePlatformStateStorage().apply { selfPostIdentifiersState.value = value }
        val routed = OwnPostChoice.routed(context, settings, name)
        assertFailsWith<IllegalStateException> { routed.updateSelfPostIdentifiersJson("""{"b::9":["90"]}""") }
        assertEquals(value, settings.selfPostIdentifiersState.value, "and nothing goes to DataStore instead")
        assertFailsWith<Exception> { WatchAlertLedgerChoice.choose(context, name) }
        Unit
    }

    private fun <T> runOffMain(block: () -> T): T =
        com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.offMain(block)
}
