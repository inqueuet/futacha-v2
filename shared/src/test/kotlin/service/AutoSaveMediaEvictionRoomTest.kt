package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.state.room.savedthread.RoomSavedThreadIndexFixture
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S2 (design part 2, 4-6): AutoSaveMediaEvictionTest's repository cases (R-2b, audit B1) on the auto-save index tables. */
@RunWith(RobolectricTestRunner::class)
class AutoSaveMediaEvictionRoomTest : AutoSaveMediaEvictionCases() {
    private val tables = RoomSavedThreadIndexFixture("auto-save-media-eviction-room")

    @BeforeTest fun useTables() = tables.install()

    @AfterTest fun closeTables() = tables.close()
}
