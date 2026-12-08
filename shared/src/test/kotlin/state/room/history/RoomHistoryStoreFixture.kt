package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.state.APP_STATE_HISTORY_MAX_ENTRIES
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.serialization.json.Json

/**
 * 12-S3 (design part 2, 3-5): the history tables under the history cases written for the file store. One database per
 * test (a fresh file); each [store] is a new [RoomHistoryStore] on the same tables, as a restarted process gets one.
 * Robolectric only.
 */
internal class RoomHistoryStoreFixture(name: String) : AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true }
    val database = HistoryTestDatabase(name)

    fun store(fileSystem: FileSystem?, tag: String, maxEntries: Int = APP_STATE_HISTORY_MAX_ENTRIES): AppStateHistoryStore =
        RoomHistoryStore(database.tables, fileSystem, json, tag, maxEntries)

    override fun close() = database.close()
}
