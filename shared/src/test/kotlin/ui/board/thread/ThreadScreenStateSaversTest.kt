package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.runtime.saveable.SaverScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The filters chosen and the gallery's switches come back after the process ends, as they were. */
class ThreadScreenStateSaversTest {
    private val scope = SaverScope { true }

    @Test fun theFiltersComeBack() {
        val chosen = setOf(ThreadFilterOption.SelfPosts, ThreadFilterOption.HighSaidane)
        val saved = with(ThreadFilterOptionsSaver) { scope.save(chosen) }!!
        assertEquals(chosen, ThreadFilterOptionsSaver.restore(saved))
        assertEquals(emptySet(), ThreadFilterOptionsSaver.restore(with(ThreadFilterOptionsSaver) { scope.save(emptySet()) }!!))
        // A name no longer known is left out.
        assertEquals(setOf(ThreadFilterOption.SelfPosts), ThreadFilterOptionsSaver.restore(listOf("SelfPosts", "Gone")))
    }

    @Test fun theGallerySwitchesComeBack() {
        val shown = ThreadModalOverlayState(isGalleryVisible = true, isCookieManagementVisible = true)
        val saved = with(ThreadModalOverlaySaver) { scope.save(shown) }!!
        assertEquals(shown, ThreadModalOverlaySaver.restore(saved))
        assertNull(ThreadModalOverlaySaver.restore(listOf(true, "x", false, false)))
    }
}
