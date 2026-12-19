package com.valoser.futacha.shared.ui.board.boards

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope

/**
 * The one owner of a screen's open dialog and of the load a dialog waits for (the history for the export selection, the
 * archive preview for the import selection). The dialog is changed only here, and every change cancels the load: closing
 * the dialog, opening another, a second press, or turning the tools off. A load that was cancelled never shows its result,
 * and of two loads only the later one does (each start cancels the earlier).
 *
 * Holding the dialog in a plain state next to a [LatestOnlyLoad] let a write that forgot the cancel open a closed dialog
 * again when the slow load came back; the load is private here so no such write can be made.
 */
@Stable
internal class DialogWithLoad<D : Any> {
    var shown by mutableStateOf<D?>(null)
        private set
    private val load = LatestOnlyLoad()

    /** Shows [dialog] (null closes), dropping any load still waited for. */
    fun show(dialog: D?) {
        load.cancel()
        shown = dialog
    }

    fun dismiss() = show(null)

    /** Shows [waiting] now (null keeps none shown) and, once [load] ends, what [result] makes of it (null closes). */
    fun <T> showAfter(scope: CoroutineScope, waiting: D?, load: suspend () -> T, result: (T) -> D?) {
        show(waiting)
        this.load.start(scope = scope, load = load, onResult = { shown = result(it) })
    }
}
