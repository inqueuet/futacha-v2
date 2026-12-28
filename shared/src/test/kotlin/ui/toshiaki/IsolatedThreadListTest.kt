package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicDroppedCatalogItem
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.ui.WithTestLastingWork
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** may 1455514772: 「隔離」 beside the catalog's orders opens the list of the isolated threads. */
@RunWith(RobolectricTestRunner::class)
class IsolatedThreadListTest {
    @get:Rule val compose = createComposeRule()

    private val entries = ClassicCatalogDroppedClass.entries.mapIndexed { index, kind ->
        ClassicDroppedCatalogItem("may/b", CatalogItem("${index + 1}", "https://may.2chan.net/b/res/${index + 1}.htm", "題名$kind", null, null, replyCount = 1), 1, classification = kind)
    }
    private val isolated = ClassicCatalogDroppedClass.entries.indexOf(ClassicCatalogDroppedClass.ISOLATED) + 1

    @Test fun theOrdersEndWithIsolatedAndTheOrderStays() {
        val chosen = mutableListOf<ClassicCatalogSort>()
        var opened = 0
        compose.setContent { WithTestLastingWork { MaterialTheme {
            ToshiakiCatalogSortDialog(ClassicCatalogSort.entries.first(), {}, { chosen += it }, onIsolated = { opened++ })
        } } }
        compose.onNodeWithTag("compat-catalog-sort-isolated").performClick()
        assertEquals(1, opened)
        assertEquals(emptyList(), chosen)
    }

    @Test fun onlyIsolatedThreadsAreListedAndTheListSaysWhenNothingIsLookedFor() {
        val only = mutableStateOf(true)
        val enable = mutableStateOf<(() -> Unit)?>(null)
        var enabled = 0
        compose.setContent { WithTestLastingWork { MaterialTheme {
            ToshiakiDroppedCatalogScreen("b", entries, onBack = {}, onOpenThread = {}, onDeleteDieEntries = {}, isolatedOnly = only.value,
                onEnableTracking = enable.value)
        } } }
        fun listed() = entries.map { it.item.id }.filter { id ->
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag("compat-dropped-row-$id")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf("$isolated"), listed())
        compose.onNodeWithTag("compat-dropped-tracking-off").assertDoesNotExist()
        // Deleting the fallen ones is not offered from a list that does not show them.
        compose.onNodeWithTag("compat-dropped-row-$isolated").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("落ちスレを履歴から削除").assertDoesNotExist()
        only.value = false
        enable.value = { enabled++ }
        compose.waitForIdle()
        assertEquals(entries.map { it.item.id }, listed())
        compose.onNodeWithTag("compat-dropped-tracking-on").performClick()
        assertEquals(1, enabled)
    }
}
