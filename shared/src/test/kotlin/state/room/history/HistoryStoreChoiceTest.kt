package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.state.openNow

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.state.AppStateHistoryFileStore
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateHistoryUnavailableException
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.HistoryStoreChoice
import com.valoser.futacha.shared.util.FileSystem
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S3 (design part 2, 1-3's table and 3-4): which store keeps the history, by the source's state - the files while
 * the database is at 14 or the import failed, the tables once the mark is there (and then never the files, even when
 * they are still in place), nothing while the database is stopped - and AppStateStore reading through the choice.
 */
@RunWith(RobolectricTestRunner::class)
class HistoryStoreChoiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val preRoom = File(context.noBackupFilesDir, "pre-room-choice")
    private val aside = File(context.noBackupFilesDir, "db-aside-choice")
    private var atFourteen = false
    private val names = mutableListOf<String>()

    @AfterTest fun reset() {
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

    private fun entry(no: Int) = ThreadHistoryEntry(
        no.toString(), "b", "題$no", "", "may", "https://may.2chan.net/b/res/$no.htm", lastVisitedEpochMillis = 1_000L + no, replyCount = no,
    )

    private class FlakyReadFileSystem(val delegate: InMemoryFileSystem = InMemoryFileSystem()) : FileSystem by delegate {
        var unreadable = false
        override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
            if (unreadable && path.contains("/entries/")) Result.failure(IllegalStateException("provider unavailable")) else delegate.readByteStream(path, block)
    }

    private suspend fun choose(name: String, files: FileSystem, fileStore: AppStateHistoryFileStore): AppStateHistoryStore =
        HistoryStoreChoice.choose(context, files, fileStore, json, readLegacyHistoryJson = { "[]" }, clearLegacyHistoryJson = {}, databaseName = name)

    @Test fun atFourteenTheHistoryStaysOnItsFiles() = runBlocking {
        val name = database("choice-14.db")
        atFourteen = true
        val files = InMemoryFileSystem()
        AppStateHistoryFileStore(files, json, "seed").persistHistorySnapshot(listOf(entry(1)))
        val fileStore = AppStateHistoryFileStore(files, json, "app")
        assertSame(fileStore, choose(name, files, fileStore))
    }

    @Test fun onRoomTheHistoryIsImportedAndTheFilesAreNotReadAgain() = runBlocking {
        val name = database("choice-room.db")
        val files = InMemoryFileSystem()
        AppStateHistoryFileStore(files, json, "seed").persistHistorySnapshot(listOf(entry(1), entry(2)))
        val first = choose(name, files, AppStateHistoryFileStore(files, json, "app"))
        assertIs<RoomHistoryStore>(first)
        assertEquals(listOf(entry(1), entry(2)), first.readHistorySnapshot(null) { "[]" })
        first.persistHistorySnapshot(listOf(entry(3), entry(1), entry(2)))
        // The files are still there (the in-memory files are not moved), but a store chosen later reads the tables.
        assertEquals(listOf(entry(1), entry(2)), AppStateHistoryFileStore(files, json, "files").readHistorySnapshot(null) { "[]" })
        val later = choose(name, files, AppStateHistoryFileStore(files, json, "app2"))
        assertIs<RoomHistoryStore>(later)
        assertEquals(listOf(entry(3), entry(1), entry(2)), later.readHistorySnapshot(null) { "[]" })
    }

    @Test fun aFailedImportLeavesTheHistoryOnItsFilesAndTellsTheSettings() = runBlocking {
        val name = database("choice-failed.db")
        val files = FlakyReadFileSystem()
        AppStateHistoryFileStore(files, json, "seed").persistHistorySnapshot(listOf(entry(1), entry(2)))
        files.unreadable = true
        val fileStore = AppStateHistoryFileStore(files, json, "app")
        assertSame(fileStore, choose(name, files, fileStore))
        assertEquals(HistoryImportStatus.Failure(1, gaveUp = false), HistoryImportStatus.failure.value)
        files.unreadable = false
        assertIs<RoomHistoryStore>(choose(name, files, AppStateHistoryFileStore(files, json, "app2")))
        assertEquals(null, HistoryImportStatus.failure.value)
    }

    @Test fun aStoppedDatabaseChoosesNothing() = runBlocking {
        val name = database("choice-stopped.db")
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 18 }
        val files = InMemoryFileSystem()
        assertFailsWith<AppStateHistoryUnavailableException> { choose(name, files, AppStateHistoryFileStore(files, json, "app")) }
        Unit
    }

    @Test fun appStateStoreReadsThroughTheChoice() = runBlocking {
        val name = database("choice-appstate.db")
        val files = InMemoryFileSystem()
        AppStateHistoryFileStore(files, json, "seed").persistHistorySnapshot(listOf(entry(5), entry(4)))
        val fileStore = AppStateHistoryFileStore(files, json, "app")
        val routed = RoutedHistoryStore(fileStore.maxEntries) { choose(name, files, fileStore) }
        val store = AppStateStore(FakePlatformStateStorage(), routed)
        try {
            assertEquals(listOf(entry(5), entry(4)), store.readHistory())
            assertIs<RoomHistoryStore>(routed.current)
            store.openNow(entry(6))
            assertEquals(listOf("6", "5", "4"), store.readHistory().map { it.threadId })
        } finally {
            store.close()
        }
    }
}
