package com.valoser.futacha.shared.state.room.savedthread

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadIndexRouting
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.SavedThreadIndexChoice
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S2 (design part 2, 1-3's table and 4-1): where the auto-save index is kept, by the source's state - index.json
 * while the database is at 14 or the import failed, the tables once the mark is there (and then never index.json, even
 * when it is still in place), nothing while the database is stopped - and a repository reading through the choice on
 * its first use, not when it is made.
 */
@RunWith(RobolectricTestRunner::class)
class SavedThreadIndexChoiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val preRoom = File(context.noBackupFilesDir, "pre-room-saved-choice")
    private val aside = File(context.noBackupFilesDir, "db-aside-saved-choice")
    private var atFourteen = false
    private val names = mutableListOf<String>()
    private val index = "$AUTO_SAVE_DIRECTORY/index.json"

    // As the app does at its start (FutachaApplication.attachBaseContext): the start's import makes the auto-save
    // repository itself, which chooses its index through what is installed.
    @kotlin.test.BeforeTest fun install() {
        com.valoser.futacha.shared.state.room.compat.installSavedThreadIndexChoice()
    }

    @AfterTest fun reset() {
        SavedThreadIndexRouting.overrideForTest = null
        SavedThreadIndexRouting.tablesChooser = null
        CompatDatabases.openerForTest = null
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

    private fun thread(no: Int) = SavedThread(
        threadId = no.toString(), boardId = "b", boardName = "虹裏", title = "題$no", storageId = "b__$no", thumbnailPath = null,
        savedAt = 1_000L + no, postCount = no, imageCount = 0, videoCount = 0, totalSize = 10L, status = SaveStatus.COMPLETED,
    )

    /** A repository that asks the choice on [name] on its first use, as the app's auto-save repository does. */
    private fun routedRepository(name: String, files: InMemoryFileSystem): SavedThreadRepository {
        SavedThreadIndexRouting.overrideForTest = { _, _, _ -> SavedThreadIndexChoice.chooser(context, name) }
        return SavedThreadRepository(files, AUTO_SAVE_DIRECTORY).also { SavedThreadIndexRouting.overrideForTest = null }
    }

    private suspend fun seed(files: InMemoryFileSystem, vararg threads: SavedThread) {
        val repository = SavedThreadRepository(files, AUTO_SAVE_DIRECTORY)
        threads.forEach { repository.addThreadToIndex(it, startedAtMillis = Long.MAX_VALUE).getOrThrow() }
    }

    private suspend fun indexJson(files: InMemoryFileSystem) =
        json.decodeFromString(SavedThreadIndex.serializer(), files.readString(index).getOrThrow()).threads.map { it.threadId }

    @Test fun atFourteenTheIndexStaysInIndexJson() = runBlocking {
        val name = database("saved-choice-14.db")
        atFourteen = true
        val files = InMemoryFileSystem()
        seed(files, thread(1))
        val repository = SavedThreadRepository(files, AUTO_SAVE_DIRECTORY)
        assertNull(SavedThreadIndexChoice.choose(context, repository, name))
        val routed = routedRepository(name, files)
        routed.addThreadToIndex(thread(2), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        assertEquals(listOf("2", "1"), indexJson(files))
    }

    @Test fun onRoomTheIndexIsImportedAndIndexJsonIsNotReadAgain() = runBlocking {
        val name = database("saved-choice-room.db")
        val files = InMemoryFileSystem()
        seed(files, thread(1), thread(2))
        val first = routedRepository(name, files)
        assertEquals(listOf("2", "1"), first.getAllThreads().map { it.threadId })
        first.addThreadToIndex(thread(3), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        // index.json is still there (the in-memory files are not moved), but every repository now reads the tables.
        assertEquals(listOf("2", "1"), indexJson(files))
        assertEquals(listOf("3", "2", "1"), routedRepository(name, files).getAllThreads().map { it.threadId })
        val repository = SavedThreadRepository(files, AUTO_SAVE_DIRECTORY)
        val chosen = assertNotNull(SavedThreadIndexChoice.choose(context, repository, name))
        assertSame(chosen, SavedThreadIndexChoice.choose(context, repository, name), "every repository of the process gets the same tables")
        assertNull(SavedThreadImportStatus.failure.value)
    }

    @Test fun aFailedImportLeavesTheIndexInIndexJsonAndTellsTheSettings() = runBlocking {
        val name = database("saved-choice-failed.db")
        val files = InMemoryFileSystem()
        files.writeString(index, "{broken").getOrThrow()
        files.writeString("$index.backup", "{broken").getOrThrow()
        assertNull(SavedThreadIndexChoice.choose(context, SavedThreadRepository(files, AUTO_SAVE_DIRECTORY), name))
        assertEquals(SavedThreadImportStatus.Failure(1, gaveUp = false), SavedThreadImportStatus.failure.value)
        // Decided for this start: index.json again, without trying again.
        assertNull(SavedThreadIndexChoice.choose(context, SavedThreadRepository(files, AUTO_SAVE_DIRECTORY), name))
        // A database opened again (here a new file) decides again.
        context.deleteDatabase(name)
        seed(files.also { it.delete(index); it.delete("$index.backup") }, thread(4))
        assertNotNull(SavedThreadIndexChoice.choose(context, SavedThreadRepository(files, AUTO_SAVE_DIRECTORY), name))
        assertNull(SavedThreadImportStatus.failure.value)
    }

    @Test fun aStoppedDatabaseDecidesNothingAndTheOperationFails() = runBlocking {
        val name = database("saved-choice-stopped.db")
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 18 }
        val files = InMemoryFileSystem()
        assertFailsWith<IllegalStateException> { SavedThreadIndexChoice.choose(context, SavedThreadRepository(files, AUTO_SAVE_DIRECTORY), name) }
        val routed = routedRepository(name, files)
        assertTrue(routed.addThreadToIndex(thread(1), startedAtMillis = Long.MAX_VALUE).isFailure, "the add fails while the database is stopped")
        assertTrue(!files.exists(index), "and nothing goes to index.json instead")
    }

    @Test fun theStartImportsTheAutoSaveIndexWhenNothingHasUsedIt() = runBlocking {
        // A person who never opens anything that auto-saves: the start still imports the index, or pre-room/ (and
        // index.json in its old place) would stay for ever (PreRoomCleanup waits for every source).
        val name = database(CompatDatabases.DEFAULT_NAME)
        val file = File(com.valoser.futacha.shared.util.AndroidFileSystem(context).resolveAbsolutePath(index))
        file.parentFile!!.mkdirs()
        file.writeText(json.encodeToString(SavedThreadIndex.serializer(), SavedThreadIndex(listOf(thread(1), thread(2)), 20L, 5L)))
        CompatDatabases.start(context, name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        CompatDatabases.allowPreRoomCleanupAgainForTest() // once per process: another test class may have run it
        CompatDatabases.cleanUpPreRoomIfDue(context)
        val rows = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT rows FROM room_import WHERE source=?", arrayOf(SavedThreadTables.SOURCE)).use { if (it.moveToFirst()) it.getInt(0) else null }
        }
        assertEquals(2, rows, "the auto-save index was imported at the start")
        assertTrue(!file.exists(), "index.json went aside")
    }
}

