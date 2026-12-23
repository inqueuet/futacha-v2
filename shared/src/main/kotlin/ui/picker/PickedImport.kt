package com.valoser.futacha.shared.ui.picker

import com.valoser.futacha.shared.util.LatestPickedRead
import kotlinx.coroutines.CoroutineScope

/**
 * The import of a picked file and the "busy" its screen shows, kept together: busy is told to end by the import that is
 * still the newest, and by [cancel]; never by one that was stopped.
 *
 * What was stopped may take its time to end (its clean-up on a slow disk), and another file may be picked meanwhile: its
 * end then neither takes the busy of the newer import away nor hands its result on. The busy a screen waited for used to
 * end only with the stopped import, so one stuck read left the screen without a way to pick again.
 *
 * Used on the main thread.
 */
internal class PickedImport(scope: CoroutineScope, private val onBusy: (Boolean) -> Unit) {
    private val reads = LatestPickedRead(scope)

    /** The newest import is still under way; one that was stopped is not. */
    val isRunning: Boolean get() = reads.isReading

    fun start(import: suspend () -> Unit) {
        val _ = reads.start { isLatest ->
            try {
                import()
            } finally {
                if (isLatest()) onBusy(false)
            }
        }
    }

    fun cancel() {
        reads.cancel()
        onBusy(false)
    }
}
