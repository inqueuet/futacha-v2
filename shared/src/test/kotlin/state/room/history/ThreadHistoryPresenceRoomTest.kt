package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.ThreadHistoryPresenceCases
import kotlin.test.AfterTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-8: ThreadHistoryPresenceTest's cases with the AppState history on the history tables. */
@RunWith(RobolectricTestRunner::class)
open class ThreadHistoryPresenceRoomTest : ThreadHistoryPresenceCases() {
    private val tables = RoomHistoryStoreFixture("thread-history-presence-room-test.db")

    @AfterTest fun closeTables() = tables.close()

    override fun historyStore(): AppStateHistoryStore = tables.store(null, "AppStateStore")
}
