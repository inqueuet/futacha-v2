package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.valoser.futacha.shared.model.CatalogNavEntryId
import com.valoser.futacha.shared.model.defaultCatalogNavEntries
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import com.valoser.futacha.shared.ui.board.catalog.CatalogNavigationBar

/**
 * Owner 2026-12-09 (standard parts): ふたちゃ's check and radio rows are one toggleable / selectable row (a tap on the
 * words toggles it, TalkBack reads one checkbox or radio button with its state), the catalog bar's actions are buttons,
 * and the other modes' rows of the shared history filter stay as they were.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaStandardRowsTest {
    @get:Rule val compose = createComposeRule()

    private fun filterSheet(standardRows: Boolean, onChange: (HistoryViewSettings) -> Unit = {}) {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            var settings by remember { mutableStateOf(HistoryViewSettings.Default) }
            HistoryFilterSheet(
                totalCount = 3, filteredCount = 3, settings = settings, boardOptions = emptyList(),
                onSettingsChanged = { settings = it; onChange(it) }, onReset = {}, onApply = {}, onDismiss = {},
                standardRows = standardRows
            )
        }}
        compose.waitForIdle()
    }

    /** The sheet's list composes only the rows it shows: scrolled to [text] first. */
    private fun row(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        compose.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
            .performScrollToNode(androidx.compose.ui.test.hasText(text))
        return compose.onNodeWithText(text)
    }

    @Test fun futachasHistoryFilterRowsToggleFromTheirWordsAndReadAsOneControl() {
        var last: HistoryViewSettings? = null
        filterSheet(standardRows = true) { last = it }
        val check = row("自分が書き込んだスレだけ")
        assertEquals(Role.Checkbox, check.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.Off, check.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState))
        check.performClick()
        assertEquals(true, last?.selfPostsOnly)
        assertEquals(ToggleableState.On, check.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState))

        val radio = row(HistoryLifeFilter.Alive.label)
        assertEquals(Role.RadioButton, radio.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        assertEquals(false, radio.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
        radio.performClick()
        assertEquals(HistoryLifeFilter.Alive, last?.lifeFilter)
        assertEquals(true, radio.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
    }

    @Test fun theOtherModesHistoryFilterRowsAreUnchanged() {
        var last: HistoryViewSettings? = null
        filterSheet(standardRows = false) { last = it }
        val check = row("自分が書き込んだスレだけ")
        assertNull(check.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        check.performClick()
        assertEquals(true, last?.selfPostsOnly)
    }

    @Test fun theCatalogBarsActionsAreButtonsNotTabs() {
        var navigated: CatalogNavEntryId? = null
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CatalogNavigationBar(menuEntries = defaultCatalogNavEntries(), onNavigate = { navigated = it })
        }}
        val refresh = compose.onNodeWithContentDescription("カタログ更新")
        val config = refresh.fetchSemanticsNode().config
        assertEquals(Role.Button, config.getOrNull(SemanticsProperties.Role))
        assertNull(config.getOrNull(SemanticsProperties.Selected))
        refresh.performClick()
        assertEquals(CatalogNavEntryId.RefreshCatalog, navigated)
    }
}
