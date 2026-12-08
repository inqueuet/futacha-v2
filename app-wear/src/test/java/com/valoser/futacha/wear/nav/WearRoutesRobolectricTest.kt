package com.valoser.futacha.wear.nav

import android.content.Context
import androidx.navigation.NavHostController
import androidx.wear.compose.navigation.WearNavigator
import androidx.wear.compose.navigation.composable
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Replaces WearScreenSelectionTest: the same rules, now as routes on the back stack. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WearRoutesRobolectricTest {
    private fun newNavController(): NavHostController {
        val nav = NavHostController(ApplicationProvider.getApplicationContext<Context>())
        nav.navigatorProvider.addNavigator(WearNavigator())
        nav.graph = nav.createGraph(startDestination = WearRoutes.HOME) {
            composable(WearRoutes.HOME) {}
            composable(WearRoutes.BOARD) {}
            composable(WearRoutes.THREAD) {}
        }
        return nav
    }

    private val boardUrl = "https://may.2chan.net/b/futaba.php?mode=cat&sort=1"

    @Test
    fun boardUrlsWithSlashesAndQueriesSurviveTheRoute() {
        val nav = newNavController()
        nav.navigate(WearRoutes.thread(boardUrl, "12345"))
        val args = nav.currentBackStackEntry!!.arguments!!
        assertEquals(WearRoutes.THREAD, nav.currentDestination!!.route)
        assertEquals(boardUrl, args.getString(WearRoutes.ARG_BOARD_URL))
        assertEquals("12345", args.getString(WearRoutes.ARG_THREAD_ID))
    }

    @Test
    fun backFromAThreadOpenedFromABoardGoesToThatBoard() {
        val nav = newNavController()
        nav.navigate(WearRoutes.board("b/1"))
        nav.navigate(WearRoutes.thread(boardUrl, "1"))
        nav.popBackStack()
        assertEquals(WearRoutes.BOARD, nav.currentDestination!!.route)
        assertEquals("b/1", nav.currentBackStackEntry!!.arguments!!.getString(WearRoutes.ARG_BOARD_ID))
        nav.popBackStack()
        assertEquals(WearRoutes.HOME, nav.currentDestination!!.route)
    }

    @Test
    fun backFromAThreadOpenedFromHomeGoesHomeAndHomeHasNothingBelow() {
        val nav = newNavController()
        nav.navigate(WearRoutes.thread(boardUrl, "1"))
        nav.popBackStack()
        assertEquals(WearRoutes.HOME, nav.currentDestination!!.route)
        // Nothing to pop: the swipe on home closes the app.
        assertFalse(nav.popBackStack())
    }
}
