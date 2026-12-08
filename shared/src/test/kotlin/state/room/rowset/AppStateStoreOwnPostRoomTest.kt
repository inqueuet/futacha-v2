package com.valoser.futacha.shared.state.room.rowset

import com.valoser.futacha.shared.state.AppStateStoreOwnPostCases
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.PlatformStateStorage
import com.valoser.futacha.shared.state.room.compat.FutachaDatabaseRowSetTables
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase
import kotlin.test.AfterTest
import kotlinx.coroutines.flow.first
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S4 (design part 2, 5-1): AppStateStoreTest's own-post cases on own_post - the settings storage routed to the table
 * as an imported start routes it; a failing write fails in the table's transaction.
 */
@RunWith(RobolectricTestRunner::class)
class AppStateStoreOwnPostRoomTest : AppStateStoreOwnPostCases() {
    private val database = HistoryTestDatabase("app-state-store-own-post-room-test.db")

    @AfterTest fun closeTables() = database.close()

    override fun ownPostStorage(): OwnPostStorage = object : OwnPostStorage {
        private val settings = FakePlatformStateStorage()
        override var failWrites = false
        private val tables = object : RowSetTablesAccess by FutachaDatabaseRowSetTables(database.opened.database) {
            override fun <T> inTransaction(block: () -> T): T {
                check(!failWrites) { "own_post write failed" }
                return FutachaDatabaseRowSetTables(database.opened.database).inTransaction(block)
            }
        }

        private fun routed(): PlatformStateStorage {
            val room = RoomOwnPostStore(tables)
            return RoutedOwnPostStorage(settings) { room }
        }

        override val storage: PlatformStateStorage = routed()
        override fun reopened(): PlatformStateStorage = routed()
        override suspend fun storedValue(): String? = RoomOwnPostStore(tables).json.first()
    }
}
