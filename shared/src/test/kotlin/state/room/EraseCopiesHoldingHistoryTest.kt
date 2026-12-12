package com.valoser.futacha.shared.state.room

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatUserDataBackup
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * P12-15 / R-5 / S-3 (owner, 2026-12-06): clearing all history also erases the copies of the user's data that still
 * hold it - the daily backups, the files set aside after a corruption and the copies from before the move to Room.
 */
@RunWith(RobolectricTestRunner::class)
class EraseCopiesHoldingHistoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backups = CompatDatabases.backupDirectory(context)
    private val aside = CompatDatabases.asideDirectory(context)
    private val preRoom = File(context.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY)
    private val stores = mutableListOf<AndroidCompatibilityStore>()

    @AfterTest fun close() {
        runBlocking { stores.forEach { it.closeForTest() } }
        listOf(backups, aside, preRoom).forEach(File::deleteRecursively)
    }

    private fun plantCopies() {
        File(aside, "1-classic_tabs_compat.db").also { it.parentFile!!.mkdirs() }.writeText("set aside")
        File(preRoom, "pre-room-1.db").also { it.parentFile!!.mkdirs() }.writeText("copy")
        File(preRoom, "1/history/files/history_store/manifest.json").also { it.parentFile!!.mkdirs() }.writeText("[]")
    }

    @Test fun theUsersStoreErasesTheBackupsTheSetAsideFilesAndThePreRoomCopiesWithItsHistory() = runBlocking {
        val store = AndroidCompatibilityStore(context).also { stores += it }
        store.initialize()
        assertNotNull(store.backUpUserDataIfDue(backups, nowMillis = System.currentTimeMillis()))
        assertTrue(CompatUserDataBackup.backups(backups).isNotEmpty())
        plantCopies()
        store.clearHistory()
        assertFalse(backups.exists(), "db-backup/ is gone")
        assertFalse(aside.exists(), "db-aside/ is gone")
        // Gemini 12-07 H-08: on a store whose sources are not all done, the erase leaves only its `erased-<number>`
        // mark (a daily backup taken after the clear is offered again); every copy and source under it is gone.
        val left = preRoom.walkTopDown().filter { it.isFile }.map { it.relativeTo(preRoom).path }.toList()
        assertTrue(left.all { Regex("erased-[0-9a-f-]+").matches(it) }, "pre-room/ keeps only the erase mark: $left")
        assertFalse(File(preRoom, "pre-room-1.db").exists())
        assertFalse(File(preRoom, "1").exists())
    }

    @Test fun aStoreOnAnotherFileLeavesTheUsersCopiesAlone() = runBlocking {
        val store = AndroidCompatibilityStore(context, databaseName = "erase-other.db").also { stores += it }
        store.initialize()
        plantCopies()
        store.clearHistory()
        assertTrue(File(aside, "1-classic_tabs_compat.db").isFile)
        assertTrue(File(preRoom, "pre-room-1.db").isFile)
        context.deleteDatabase("erase-other.db")
        Unit
    }
}
