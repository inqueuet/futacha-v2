package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.ui.toshiaki.toshiakiFastScrollbarTarget
import com.valoser.futacha.shared.ui.toshiaki.toshiakiFastScrollbarDragTarget
import kotlin.test.Test
import kotlin.test.assertEquals

class CompatFastScrollbarTest {
    @Test
    fun tapAndDragMapTheTrackToTheList() {
        assertEquals(0, toshiakiFastScrollbarTarget(100, 1_000, 0f))
        assertEquals(50, toshiakiFastScrollbarTarget(100, 1_000, 500f))
        assertEquals(99, toshiakiFastScrollbarTarget(100, 1_000, 1_500f))
    }

    @Test
    fun thumbDragIsRelativeAndDoesNotJumpOnPointerDown() {
        assertEquals(
            400,
            toshiakiFastScrollbarDragTarget(400, 1_000, 100, 1_000, dragDeltaY = 0f)
        )
        assertEquals(
            500,
            toshiakiFastScrollbarDragTarget(400, 1_000, 100, 1_000, dragDeltaY = 100f)
        )
        assertEquals(
            300,
            toshiakiFastScrollbarDragTarget(400, 1_000, 100, 1_000, dragDeltaY = -100f)
        )
    }
}
