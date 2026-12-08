package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.state.room.savedthread.RoomSavedThreadIndexFixture
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S2 (design part 2, 4-6): AutoSaveStorageMaintenanceTest's auto-save cases on the auto-save index tables. */
@RunWith(RobolectricTestRunner::class)
class AutoSaveStorageMaintenanceRoomTest : AutoSaveStorageMaintenanceCases() {
    private val tables = RoomSavedThreadIndexFixture("auto-save-storage-maintenance-room")

    @BeforeTest fun useTables() = tables.install()

    @AfterTest fun closeTables() = tables.close()
}
