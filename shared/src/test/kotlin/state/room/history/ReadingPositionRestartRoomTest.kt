package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.ReadingPositionRestartCases
import com.valoser.futacha.shared.util.FileSystem
import kotlin.test.AfterTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S3 (design part 2, 3-5): ReadingPositionRestartTest's case on the history tables. */
@RunWith(RobolectricTestRunner::class)
class ReadingPositionRestartRoomTest : ReadingPositionRestartCases() {
    private val tables = RoomHistoryStoreFixture("reading-position-room-test.db")

    @AfterTest fun closeTables() = tables.close()

    override fun historyStore(files: FileSystem, tag: String): AppStateHistoryStore = tables.store(files, tag)
}
