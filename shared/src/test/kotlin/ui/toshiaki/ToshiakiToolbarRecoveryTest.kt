package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.reconcileCompatToolbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ToshiakiToolbarRecoveryTest {
    private val custom = listOf(ClassicToolbarItem("privacy", 0, true))

    @Test fun catalogAndThreadFailuresBothProduceUsableDefaults() = runBlocking {
        for (failed in listOf(ClassicToolbarSurface.CATALOG, ClassicToolbarSurface.THREAD)) {
            val result = loadCompatToolbarsWithRecovery(emptyMap()) { surface ->
                if (surface == failed) error("test IO failure") else custom
            }
            assertEquals(ClassicToolbarSurface.entries.toSet(), result.items.keys)
            assertEquals(setOf(failed), result.failedSurfaces)
            assertEquals(reconcileCompatToolbar(failed, emptyList()), result.items[failed])
            assertTrue(result.items.getValue(failed).any { it.key == "post" && it.active })
        }
    }

    @Test fun oneSurfaceFailureDoesNotDiscardOtherSuccessfullyLoadedToolbars() = runBlocking {
        val result = loadCompatToolbarsWithRecovery(emptyMap()) {
            if (it == ClassicToolbarSurface.VIEWER) error("test IO failure") else custom
        }
        assertEquals(setOf(ClassicToolbarSurface.VIEWER), result.failedSurfaces)
        assertSame(custom, result.items[ClassicToolbarSurface.CATALOG])
        assertSame(custom, result.items[ClassicToolbarSurface.THREAD])
    }

    @Test fun aLaterFailureKeepsTheLastSuccessfullyLoadedConfiguration() = runBlocking {
        val previous = ClassicToolbarSurface.entries.associateWith { custom }
        val result = loadCompatToolbarsWithRecovery(previous) { error("test IO failure") }
        assertEquals(previous, result.items)
        assertEquals(ClassicToolbarSurface.entries.toSet(), result.failedSurfaces)
    }

    @Test fun retryReplacesFallbacksWithTheSavedConfigurationAndClearsFailures() = runBlocking {
        val failed = loadCompatToolbarsWithRecovery(emptyMap()) { error("test IO failure") }
        val recovered = loadCompatToolbarsWithRecovery(failed.items) { custom }
        assertTrue(recovered.failedSurfaces.isEmpty())
        assertEquals(ClassicToolbarSurface.entries.associateWith { custom }, recovered.items)
    }

    @Test fun cancellationPropagatesWithoutBeingPublishedAsADefaultConfiguration() = runBlocking<Unit> {
        val requested = mutableListOf<ClassicToolbarSurface>()
        assertFailsWith<CancellationException> {
            loadCompatToolbarsWithRecovery(emptyMap()) {
                requested += it
                throw CancellationException("test cancellation")
            }
        }
        assertEquals(listOf(ClassicToolbarSurface.CATALOG), requested)
    }

    @Test fun aSuccessfullyReadEmptyOrInactiveToolbarIsPreserved() = runBlocking {
        val inactive = custom.map { it.copy(active = false) }
        val result = loadCompatToolbarsWithRecovery(emptyMap()) {
            if (it == ClassicToolbarSurface.CATALOG) emptyList() else inactive
        }
        assertTrue(result.failedSurfaces.isEmpty())
        assertEquals(emptyList(), result.items[ClassicToolbarSurface.CATALOG])
        assertSame(inactive, result.items[ClassicToolbarSurface.THREAD])
    }
}
