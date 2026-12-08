package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateStoreHistoryCases
import com.valoser.futacha.shared.util.FileSystem
import kotlin.test.AfterTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S3 (design part 2, 3-5): AppStateStoreTest's history cases on the history tables. */
@RunWith(RobolectricTestRunner::class)
class AppStateStoreRoomHistoryTest : AppStateStoreHistoryCases() {
    private val tables = RoomHistoryStoreFixture("app-state-store-room-history-test.db")

    @AfterTest fun closeTables() = tables.close()

    override fun historyStore(fileSystem: FileSystem, tag: String, maxEntries: Int): AppStateHistoryStore =
        tables.store(fileSystem, tag, maxEntries)

    override fun historyStoreWithoutFiles(): AppStateHistoryStore? = tables.store(null, "AppStateStoreTest")
}
