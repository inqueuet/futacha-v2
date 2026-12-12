package com.valoser.futacha.shared.classic.shared

import org.junit.Rule

/*
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §8-1): today's characterization tests, with the same expectations, on the one
 * table of an imported device (RoomBoardStore, the passes in the compatibility store). Each subclass runs every test of
 * its class; not one expectation is changed.
 */

class SharedBoardsModesOnTableTest : SharedBoardsModesCharacterizationTest() {
    @get:Rule val onTable = BoardRouteForTest.OnTable()
}

class FutachaOnlyOnTableTest : FutachaOnlyCharacterizationTest() {
    @get:Rule val onTable = BoardRouteForTest.OnTable()
}

class FutaberOnlyOnTableTest : FutaberOnlyCharacterizationTest() {
    @get:Rule val onTable = BoardRouteForTest.OnTable()
}

class FtutterOnlyOnTableTest : FtutterOnlyCharacterizationTest() {
    @get:Rule val onTable = BoardRouteForTest.OnTable()
}

class ToshiakiOnlyOnTableTest : ToshiakiOnlyCharacterizationTest() {
    @get:Rule val onTable = BoardRouteForTest.OnTable()
}

class SharedBoardsD1RegressionOnTableTest : SharedRestoredBoardsTest() {
    @get:Rule val onTable = BoardRouteForTest.OnTable()
}

class BoardKeyedSettingsOnTableTest : BoardKeyedSettingsTest() {
    @get:Rule val onTable = BoardRouteForTest.OnTable()
}

/** The subclasses above really run on the table: the route, and a write that lands in compat_board, not DataStore. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class BoardRouteForTestOnTableTest {
    @get:Rule val onTable = BoardRouteForTest.OnTable()

    @kotlin.test.Test fun theStoresOfTheOnTableTestsAreOnTheTable() = SingleMode.withStores { compat, state ->
        kotlin.test.assertTrue(state.boardRoute() is com.valoser.futacha.shared.state.AppStateBoardRoute.Table)
        kotlin.test.assertEquals(SingleMode.boards, compat.appBoards.value, "withStores' setBoards went to the table")
    }
}
