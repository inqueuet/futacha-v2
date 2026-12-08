package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.HistoryTombstonePersistenceCases
import kotlin.test.AfterTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S3 (design part 2, 3-5): HistoryTombstonePersistenceTest's restart cases on the history tables. */
@RunWith(RobolectricTestRunner::class)
class HistoryTombstonePersistenceRoomTest : HistoryTombstonePersistenceCases() {
    private val tables = RoomHistoryStoreFixture("history-tombstone-room-test.db")

    @AfterTest fun closeTables() = tables.close()

    override fun historyStore(tag: String): AppStateHistoryStore = tables.store(files, tag)
}
