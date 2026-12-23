package com.valoser.futacha.shared.ui.picker

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The busy a screen shows belongs to the newest import: a stopped one, however late it ends, neither keeps it nor takes it away. */
@OptIn(ExperimentalCoroutinesApi::class)
class PickedImportTest {
    private class Screen(scope: CoroutineScope) {
        var busy = false
        val import = PickedImport(scope) { busy = it }

        /** As the pickers do: busy from the press on. */
        fun pick(work: suspend () -> Unit) {
            check(!import.isRunning) { "a pick while an import runs" }
            busy = true
            import.start(work)
        }
    }

    @Test
    fun aStoppedImportThatDoesNotEndLetsTheNextOneBePicked() = runTest {
        val screen = Screen(this)
        val firstEnds = CompletableDeferred<Unit>()
        val secondEnds = CompletableDeferred<Unit>()
        screen.pick { try { awaitCancellation() } finally { withContext(NonCancellable) { firstEnds.await() } } }
        runCurrent()
        assertTrue(screen.busy && screen.import.isRunning)
        screen.import.cancel()
        assertFalse(screen.busy, "not busy once stopped, though the import has not ended")
        assertFalse(screen.import.isRunning)

        screen.pick { secondEnds.await() }
        runCurrent()
        firstEnds.complete(Unit)
        runCurrent()
        assertTrue(screen.busy, "the stopped import's end took the busy of the newer one away")
        secondEnds.complete(Unit)
        runCurrent()
        assertFalse(screen.busy)
        assertFalse(screen.import.isRunning)
    }

    /** Stopped before it began: its body, and a finally in it, never runs. */
    @Test
    fun anImportStoppedBeforeItBeganLeavesNoBusy() = runTest {
        val screen = Screen(this)
        var ran = 0
        screen.pick { ran++ }
        screen.import.cancel()
        assertFalse(screen.busy)
        runCurrent()
        assertEquals(0, ran)
        screen.pick { ran++ }
        runCurrent()
        assertEquals(1, ran)
        assertFalse(screen.busy)
    }
}
