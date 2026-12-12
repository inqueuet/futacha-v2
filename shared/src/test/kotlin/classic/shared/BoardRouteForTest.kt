package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.AppStateBoardRoute
import com.valoser.futacha.shared.state.AppStateBoardStore
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.room.compat.RoomBoardStore
import kotlinx.coroutines.CoroutineScope
import org.junit.rules.ExternalResource

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §8-1): the board tests' stores, on today's two stores (DataStore `boards_json`
 * and today's sync) or on the one table of an imported device. The `*OnTableTest` subclasses run the same tests, with
 * the same expectations, on the table through [OnTable].
 */
object BoardRouteForTest {
    @Volatile var onTable: Boolean = false

    /** Sets [onTable] around each test of the class that holds it as a rule. */
    class OnTable : ExternalResource() {
        override fun before() { onTable = true }
        override fun after() { onTable = false }
    }

    /**
     * The AppState store of a board test. On the table, its boards are those of [compat] (called once the choice is
     * read, after [started]).
     */
    internal fun appStateStore(
        historyStore: AppStateHistoryStore? = null,
        compat: () -> AndroidCompatibilityStore
    ): AppStateStore {
        if (!onTable) return AppStateStore(FakePlatformStateStorage(), historyStore)
        val table = lazy { AppStateBoardRoute.Table(RoomBoardStore(compat())) }
        return AppStateStore(FakePlatformStateStorage(), historyStore, boardStore = object : AppStateBoardStore {
            override fun start(scope: CoroutineScope) = Unit
            override suspend fun route(): AppStateBoardRoute = table.value
        })
    }

    /** After `compat.initialize()`: on the table, the boards are taken as imported and the choice is started. */
    internal fun started(state: AppStateStore, compat: AndroidCompatibilityStore) {
        if (!onTable) return
        compat.takeBoardsAsOnTableForTest()
        state.startBoardStoreChoice()
    }
}
