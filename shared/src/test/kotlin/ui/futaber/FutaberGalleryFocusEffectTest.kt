package com.valoser.futacha.shared.ui.futaber

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The picture list goes to the picture the viewer showed: the request was taken away before the scroll, and ended it. */
@RunWith(RobolectricTestRunner::class)
class FutaberGalleryFocusEffectTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theListGoesToThePictureAndTheRequestEnds() {
        var asked by mutableStateOf<Int?>(80)
        // The pictures come after the list is there: with them there at once, the scroll went before the effect could be ended.
        var pictures by mutableStateOf(0)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val state = rememberLazyGridState()
            val focus = remember { mutableStateOf(asked) }
            FutaberGalleryFocusEffect(state, focus.value) { focus.value = null; asked = null }
            LazyVerticalGrid(GridCells.Fixed(2), Modifier.height(200.dp), state) {
                items(pictures) { Box(Modifier.size(50.dp).testTag("picture-$it")) }
            }
        } }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(80, asked, "kept until the list is there"); pictures = 100 }
        compose.waitForIdle()
        compose.onNodeWithTag("picture-80").assertIsDisplayed()
        compose.runOnIdle { assertNull(asked) }
    }
}
