package com.valoser.futacha.shared.state.room.history

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.state.AppStateHistoryFileStore
import com.valoser.futacha.shared.state.AppStateSeedDefaults
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.HistoryStoreChoice
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The 12-S3 fix (fresh install): the history is read before the first start's seed is written (the seed runs from the
 * UI), so the choice met no source at all. It must not import (and mark) that empty history: the seed reaches the
 * tables once written, exactly once - a history the user cleared stays cleared - and an upgrade imports its own
 * history, never the seed.
 */
@RunWith(RobolectricTestRunner::class)
class HistoryFirstStartSeedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val preRoom = File(context.noBackupFilesDir, "pre-room-seed")
    private val aside = File(context.noBackupFilesDir, "db-aside-seed")
    private val names = mutableListOf<String>()

    @AfterTest fun reset() {
        CompatDatabases.openerForTest = null
        names.forEach(context::deleteDatabase)
    }

    private fun database(name: String): String {
        context.deleteDatabase(name)
        names += name
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, usableSpace = { _, _ -> Long.MAX_VALUE }, forceHelperForTest = force, onSetAside = onSetAside)
        }
        return name
    }

    private fun entry(no: Int) = ThreadHistoryEntry(
        no.toString(), "b", "題$no", "", "may", "https://may.2chan.net/b/res/$no.htm", lastVisitedEpochMillis = 1_000L + no, replyCount = no,
    )

    private val seed = listOf(entry(1))

    /** One start: the store as createAppStateStore builds it (the preferences and files survive between starts). */
    private inner class Start(name: String, val storage: FakePlatformStateStorage, val files: InMemoryFileSystem) {
        val fileStore = AppStateHistoryFileStore(files, json, "app")
        val routed = RoutedHistoryStore(fileStore.maxEntries) {
            HistoryStoreChoice.choose(
                context, files, fileStore, json,
                readLegacyHistoryJson = { storage.historyJson.first() },
                clearLegacyHistoryJson = { storage.updateHistoryJson("[]") },
                databaseName = name,
            )
        }
        val store = AppStateStore(storage, routed)

        suspend fun seed() = store.seedIfEmpty(AppStateSeedDefaults(boards = emptyList(), history = seed))
    }

    private suspend fun <T> start(name: String, storage: FakePlatformStateStorage, files: InMemoryFileSystem, block: suspend Start.() -> T): T {
        val start = Start(name, storage, files)
        return try { start.block() } finally { start.store.close() }
    }

    @Test fun aFreshInstallShowsTheSeedOnceAndAClearedHistoryStaysCleared() = runBlocking {
        val name = database("seed-fresh.db")
        val storage = FakePlatformStateStorage()
        val files = InMemoryFileSystem()
        start(name, storage, files) {
            // The UI reads the history before its LaunchedEffect seeds it.
            assertEquals(emptyList(), store.readHistory())
            seed()
            assertEquals(seed, store.readHistory())
            assertIs<RoomHistoryStore>(routed.current)
        }
        start(name, storage, files) {
            seed()
            assertEquals(seed, store.readHistory())
            assertIs<RoomHistoryStore>(routed.current)
            store.clearHistory()
            assertEquals(emptyList(), store.readHistory())
        }
        start(name, storage, files) {
            assertEquals(emptyList(), store.readHistory())
            seed()
            assertEquals(emptyList(), store.readHistory())
        }
    }

    @Test fun anUpgradeWithTheOldPreferenceImportsItNotTheSeed() = runBlocking {
        val name = database("seed-upgrade-json.db")
        val storage = FakePlatformStateStorage()
        storage.historyState.value = json.encodeToString(ListSerializer(ThreadHistoryEntry.serializer()), listOf(entry(7), entry(6)))
        val files = InMemoryFileSystem()
        start(name, storage, files) {
            assertEquals(listOf(entry(7), entry(6)), store.readHistory())
            assertIs<RoomHistoryStore>(routed.current)
            seed()
            assertEquals(listOf(entry(7), entry(6)), store.readHistory())
        }
    }

    @Test fun anUpgradeWithTheFilesImportsThemNotTheSeed() = runBlocking {
        val name = database("seed-upgrade-files.db")
        val storage = FakePlatformStateStorage()
        val files = InMemoryFileSystem()
        AppStateHistoryFileStore(files, json, "old").persistHistorySnapshot(listOf(entry(8)))
        start(name, storage, files) {
            assertEquals(listOf(entry(8)), store.readHistory())
            assertIs<RoomHistoryStore>(routed.current)
            seed()
            assertEquals(listOf(entry(8)), store.readHistory())
        }
    }
}
