package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.state.room.savedthread.RoomSavedThreadIndexFixture
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S2 (design part 2, 4-6): SavedThreadRepositoryTest's index cases on the auto-save index tables. */
@RunWith(RobolectricTestRunner::class)
class SavedThreadRepositoryRoomTest : SavedThreadRepositoryCases() {
    private val tables = RoomSavedThreadIndexFixture("saved-thread-repository-room")

    @BeforeTest fun useTables() = tables.install()

    @AfterTest fun closeTables() = tables.close()
}
