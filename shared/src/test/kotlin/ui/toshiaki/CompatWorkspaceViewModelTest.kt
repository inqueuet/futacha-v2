package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.ui.util.ScreenScopedViewModelStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame

// 11-5C: the としあき workspace moved from `remember` into a ViewModel owned by the screen's own store. Its lifetime
// must stay the screen's (U-1): one model per composition, cleared when the composition leaves.
class CompatWorkspaceViewModelTest {
    @Test fun aFreshModelStartsAsTheRememberedValuesDid() {
        val model = ToshiakiWorkspaceViewModel()
        assertEquals(ClassicWorkspaceState(), model.state)
        assertEquals(emptyList(), model.boards)
        assertEquals(emptyMap(), model.preferences)
        assertFalse(model.boardsLoaded || model.historiesLoaded || model.workspaceLoaded || model.preferencesLoaded)
    }

    @Test fun oneStoreKeepsItsModelAndAnotherStoreGetsItsOwn() {
        val first = ScreenScopedViewModelStore()
        val second = ScreenScopedViewModelStore()
        val a = first.get(ToshiakiWorkspaceViewModel::class) { ToshiakiWorkspaceViewModel() }
        assertSame(a, first.get(ToshiakiWorkspaceViewModel::class) { ToshiakiWorkspaceViewModel() })
        assertNotSame(a, second.get(ToshiakiWorkspaceViewModel::class) { ToshiakiWorkspaceViewModel() })
    }

    @Test fun clearingTheStoreStartsOver() {
        val scoped = ScreenScopedViewModelStore()
        val a = scoped.get(ToshiakiWorkspaceViewModel::class) { ToshiakiWorkspaceViewModel() }
        a.preferencesLoaded = true

        scoped.clear()

        val b = scoped.get(ToshiakiWorkspaceViewModel::class) { ToshiakiWorkspaceViewModel() }
        assertNotSame(a, b)
        assertFalse(b.preferencesLoaded)
    }
}
