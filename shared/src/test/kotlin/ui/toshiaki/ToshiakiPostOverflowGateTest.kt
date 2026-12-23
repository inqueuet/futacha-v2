package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.classicToolbarMaster
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The posting form's "その他" menu goes through the same gate as the toolbar: while the form is at work every item is
 * shown unusable and a press runs nothing. Before, an item there was usable whenever its command existed, so a reset or
 * a discard moved off the toolbar ran while an attachment was being kept.
 */
@RunWith(RobolectricTestRunner::class)
class ToshiakiPostOverflowGateTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theMenuRunsNoCommandWhileTheFormIsAtWork() {
        var busy by mutableStateOf(true)
        val ran = mutableListOf<String>()
        val keys = classicToolbarMaster(ClassicToolbarSurface.POST).map { it.key }
        val commands = ToshiakiPostCommands({ busy }, (keys + "paste").associateWith { key -> { ran += key } })
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            SecondaryToolbarOverflowPopup(
                surface = ClassicToolbarSurface.POST,
                items = keys.mapIndexed { index, key -> ClassicToolbarItem(key, index, active = false) },
                commands = commands,
                onDismiss = {},
            )
        }}
        val labels = keys.map { toshiakiToolbarLabel(ClassicToolbarSurface.POST, it) } + "画像を貼り付け"
        labels.forEach { label ->
            compose.onNodeWithText(label).assertIsNotEnabled()
            compose.onNodeWithText(label).performClick()
        }
        compose.waitForIdle()
        assertEquals(emptyList(), ran)
        busy = false
        compose.waitForIdle()
        labels.forEach { compose.onNodeWithText(it).assertIsEnabled() }
        compose.onNodeWithText(toshiakiToolbarLabel(ClassicToolbarSurface.POST, "reset")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("reset"), ran)
    }
}
