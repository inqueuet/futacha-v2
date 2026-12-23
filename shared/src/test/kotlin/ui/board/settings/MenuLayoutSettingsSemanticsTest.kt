package com.valoser.futacha.shared.ui.board.settings

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.model.CatalogNavEntryPlacement
import com.valoser.futacha.shared.model.ThreadMenuEntryPlacement
import com.valoser.futacha.shared.model.defaultCatalogNavEntries
import com.valoser.futacha.shared.model.defaultThreadMenuEntries
import com.valoser.futacha.shared.ui.board.catalog.toMeta
import com.valoser.futacha.shared.ui.board.thread.toMeta
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The two menu layout settings say to TalkBack, for every entry: its name once (not again from its icon), which
 * placement is chosen, and which entry each move button moves (2026-12-15: every move button said only 左へ移動).
 */
@RunWith(RobolectricTestRunner::class)
class MenuLayoutSettingsSemanticsTest {
    @get:Rule val compose = createComposeRule()

    private fun SemanticsNodeInteractionsProvider.count(matcher: androidx.compose.ui.test.SemanticsMatcher) =
        onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun selectedChips(label: String): List<Boolean> = compose.onAllNodes(hasText(label, substring = false))
        .fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.Selected) }

    @Test fun theCatalogMenuSaysEachEntryOnceAndItsPlacement() {
        val entries = defaultCatalogNavEntries()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                GlobalSettingsCatalogMenuSection(entries, GlobalSettingsCatalogMenuCallbacks({}, { _, _ -> }, { _, _ -> }))
            }
        }}
        compose.onNodeWithText("カタログメニュー構成").performClick()
        compose.waitForIdle()
        val state = resolveCatalogMenuConfigState(entries)
        for (item in state.allEntries) {
            val label = item.id.toMeta().label
            assertEquals(1, compose.count(hasContentDescription("${label}を左へ移動")), label)
            assertEquals(1, compose.count(hasContentDescription("${label}を右へ移動")), label)
            // Said by an icon only in the preview of the bar, never beside its own text.
            val inBar = if (item.placement == CatalogNavEntryPlacement.BAR) 1 else 0
            assertEquals(inBar, compose.count(hasContentDescription(label, substring = false)), label)
        }
        assertEquals(state.allEntries.map { it.placement == CatalogNavEntryPlacement.BAR }, selectedChips("バー"))
        assertEquals(state.allEntries.map { it.placement == CatalogNavEntryPlacement.HIDDEN }, selectedChips("非表示"))
    }

    @Test fun theThreadMenuSaysEachEntryOnceAndItsPlacement() {
        val entries = defaultThreadMenuEntries()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                GlobalSettingsThreadMenuSection(entries, GlobalSettingsThreadMenuCallbacks({}, { _, _, _ -> }, { _, _ -> }))
            }
        }}
        compose.onNodeWithText("スレッドメニュー構成").performClick()
        compose.waitForIdle()
        val state = resolveThreadMenuConfigState(entries)
        val all = state.barEntries + state.sheetEntries + state.hiddenEntries
        for (item in all) {
            val label = item.id.toMeta().label
            assertEquals(1, compose.count(hasContentDescription("${label}を左へ移動")), label)
            // Said by an icon only in the previews of the bar and the sheet, never beside its own text.
            val previewed = if (item in state.hiddenEntries) 0 else 1
            assertEquals(previewed, compose.count(hasContentDescription(label, substring = false)), label)
        }
        val placements = selectedChips("バー").zip(selectedChips("設定")).zip(selectedChips("非表示"))
        assertEquals(all.size, placements.size)
        placements.forEach { (barSheet, hidden) -> assertEquals(1, listOf(barSheet.first, barSheet.second, hidden).count { it }) }
        assertEquals(state.barEntries.size, selectedChips("バー").count { it })
    }
}
