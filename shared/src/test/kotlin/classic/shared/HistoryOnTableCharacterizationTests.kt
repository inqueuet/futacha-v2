package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.classic.CompatHistoryPersistenceTest
import com.valoser.futacha.shared.classic.SharedDeletionCancellationTest
import com.valoser.futacha.shared.classic.SharedTabDeletionTest
import com.valoser.futacha.shared.state.room.history.ThreadHistoryPresenceRoomTest
import com.valoser.futacha.shared.ui.DismissHistoryEntriesTest
import com.valoser.futacha.shared.ui.toshiaki.CompatTabCloseHistoryBatchTest
import kotlinx.coroutines.flow.first
import org.junit.Rule

/*
 * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 8-1): today's history tests, with the same expectations, on an imported
 * device - としあき(仮)'s history on history_entry's rows (and futacha's on the tables where the class has a Room
 * variant). Each subclass runs every test of its class; not one expectation is changed. The board tests run with both
 * the boards and the history on the table too.
 *
 * Left out, as they make no compatibility store: CompatHistorySupportTest, CompatHistoryToolsTest,
 * CompatibilitySettingsBackupTest and FtutterBackupImportTest (pure functions or fakes).
 */

class SharedHistorySyncOnTableTest : SharedHistorySyncRoomTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class HistoryTodayOnTableTest : HistoryTodayCharacterizationTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class ThreadHistoryPresenceOnTableTest : ThreadHistoryPresenceRoomTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class CompatHistoryPersistenceOnTableTest : CompatHistoryPersistenceTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class CompatTabCloseHistoryBatchOnTableTest : CompatTabCloseHistoryBatchTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class DismissHistoryEntriesOnTableTest : DismissHistoryEntriesTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class SharedTabDeletionHistoryOnTableTest : SharedTabDeletionTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class SharedDeletionCancellationHistoryOnTableTest : SharedDeletionCancellationTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class SharedTabsRemainingHistoryOnTableTest : SharedTabsMigrationRegressionTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class SharedBoardsModesHistoryOnTableTest : SharedBoardsModesCharacterizationTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class SharedBoardsModesBothOnTableTest : SharedBoardsModesCharacterizationTest() {
    @get:Rule val boardsOnTable = BoardRouteForTest.OnTable()
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class ToshiakiOnlyHistoryOnTableTest : ToshiakiOnlyCharacterizationTest() {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

class ToshiakiOnlyBothOnTableTest : ToshiakiOnlyCharacterizationTest() {
    @get:Rule val boardsOnTable = BoardRouteForTest.OnTable()
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()
}

/** The subclasses above really run on the rows: a history write lands on history_entry, not compat_history. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class HistoryRouteForTestOnTableTest {
    @get:Rule val historyOnTable = HistoryRouteForTest.OnTable()

    @kotlin.test.Test fun theStoresOfTheOnTableTestsAreOnTheRows() = SingleMode.withStores { compat, _ ->
        kotlin.test.assertTrue(compat.historyOnTable)
        compat.upsertHistory(
            com.valoser.futacha.shared.classic.ClassicHistoryEntry(
                "https://may.2chan.net/b/res/1.htm", "https://may.2chan.net/b/res/1.htm", compat.boards.first().first().key, "板", "1", "題",
                contentUpdatedAtEpochMillis = 5,
            )
        )
        val counts = compat.withSqlForTest { sql ->
            sql.longForQuery("SELECT COUNT(*) FROM history_entry WHERE in_compat = 1", null) to sql.longForQuery("SELECT COUNT(*) FROM compat_history", null)
        }
        kotlin.test.assertEquals(1L to 0L, counts)
    }
}
