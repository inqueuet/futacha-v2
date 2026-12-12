package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.room.history.RoomHistoryStoreFixture
import kotlin.test.AfterTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S3 (design part 2, 3-5): SharedHistorySyncTest's copy cases with the AppState history on the history tables. */
@RunWith(RobolectricTestRunner::class)
open class SharedHistorySyncRoomTest : SharedHistorySyncCases() {
    private val tables = RoomHistoryStoreFixture("shared-history-sync-room-test.db")

    @AfterTest fun closeTables() = tables.close()

    override fun historyStore(): AppStateHistoryStore? = tables.store(null, "AppStateStore")
}
