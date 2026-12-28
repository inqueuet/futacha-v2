package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.valoser.futacha.shared.ui.WithTestLastingWork
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** may 1455537001: the drawer's list is pulled down to refresh the tabs, and its width is chosen. */
@RunWith(RobolectricTestRunner::class)
class FtutterDrawerRefreshTest {
    @get:Rule val compose = createComposeRule()

    private val rows = (1..3).map { FtutterTabView("https://may.2chan.net/b/res/$it.htm", null, FtutterTabNumbers(0, null), protected = false, isTab = true) }

    @Test fun pullingTheListRefreshesAndTheDrawerTellsHowItGoes() {
        var asked = 0
        var stopped = 0
        val refreshing = mutableStateOf(false)
        val progress = mutableStateOf<Pair<Int, Int>?>(null)
        val result = mutableStateOf<String?>("前の更新の知らせ")
        val answer = mutableStateOf<String?>(null)
        compose.setContent { WithTestLastingWork { MaterialTheme {
            FtutterDrawerPanel(FtutterDrawerContent.TABS, rows, FtutterDrawerFilter(), 0, FtutterDismissDirection.NONE, FtutterDesignSettings(),
                {}, {}, { null }, {}, {}, {}, {}, onRefreshTabs = { asked++; answer.value }, refreshingTabs = refreshing.value,
                refreshProgress = progress.value, refreshResult = result.value, onStopRefresh = { stopped++ })
        } } }
        val notice = compose.onNodeWithTag("ftutter-drawer-refresh-notice")
        notice.assertDoesNotExist() // an earlier refresh's words are not told again
        compose.onNodeWithTag("ftutter-drawer-list").performTouchInput { swipeDown(startY = 10f, endY = height - 10f, durationMillis = 400) }
        compose.waitForIdle()
        assertEquals(1, asked)
        refreshing.value = true; progress.value = 1 to 3; result.value = null
        compose.waitForIdle()
        compose.onNode(hasText("タブを更新しています 1/3")).assertExists()
        compose.onNodeWithTag("ftutter-drawer-refresh-stop").performClick()
        assertEquals(1, stopped)
        refreshing.value = false; result.value = "1件を取得できませんでした"
        compose.mainClock.advanceTimeBy(100)
        notice.assertTextEquals("1件を取得できませんでした")
        answer.value = FTUTTER_NO_TABS_TO_REFRESH
        compose.onNodeWithTag("ftutter-drawer-list").performTouchInput { swipeDown(startY = 10f, endY = height - 10f, durationMillis = 400) }
        compose.mainClock.advanceTimeBy(100)
        notice.assertTextEquals(FTUTTER_NO_TABS_TO_REFRESH)
    }

    @Test fun theWidthIsTheOriginalsUnlessChosen() {
        for (unknown in listOf(null, "", "abc", "10", "100")) assertEquals(FTUTTER_DRAWER_WIDTH_STANDARD, drawerWidth(unknown), "$unknown")
        for ((percent, _) in FTUTTER_DRAWER_WIDTHS) assertEquals(percent, drawerWidth("$percent"))
    }

    private fun drawerWidth(value: String?) =
        parseFtutterTabSettings(buildMap { value?.let { put(com.valoser.futacha.shared.classic.ftutter.FtutterKeys.DRAWER_WIDTH, it) } }).drawerWidthPercent
}
