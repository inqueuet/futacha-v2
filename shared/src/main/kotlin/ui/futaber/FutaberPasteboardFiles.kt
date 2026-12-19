package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.WorkQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The owner of the pasteboard's picture files. It lives as long as the pasteboard (the app's preferences), not as long
 * as a screen. Every write and delete of these files runs on its one queue, one at a time and to its end, whatever
 * happens to the screen that asked: a picture written but never listed, or a row removed with its picture left, would
 * stay in the folder with nothing pointing at it.
 *
 * Before, each screen launched this work on its own scope made uncancellable (`scope.launch(NonCancellable)`): nobody
 * owned it, and a screen recreated meanwhile ran its work beside the old one's. A launch with NonCancellable is now
 * refused everywhere (DetachedWorkArchitectureTest).
 *
 * What it keeps:
 * - **To the end**: the work is past its commit from its first step, so neither a screen going nor anything else stops
 *   it once it started; the asker's thread is free at once (the work runs on the queue's own thread).
 * - **One at a time, in order** ([WorkQueue]): two screens' work never runs side by side.
 * - **Failures** are logged with what was being done, and the next work goes on. A full queue ([MAX_WAITING] waiting)
 *   refuses at once and is logged the same way: what it refused leaves at most a picture no row points at.
 */
internal class FutaberPasteboardFiles(
    private val queue: WorkQueue = WorkQueue("futaber-pasteboard-files", maxRequests = MAX_WAITING),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val logFailure: (String, Throwable) -> Unit = { what, failure -> Logger.e(FUTABER_TAG, "Pasteboard files: $what", failure) },
) {
    /** Runs [work] on the queue to its end; a failure is logged with [what]. */
    fun runToTheEnd(what: String, work: suspend () -> Unit) {
        scope.launch {
            queue.run(WorkQueue.CallerCancel.FreeAtOnce) { commit { work() } }
                .onFailure { logFailure(what, it) }
        }
    }

    companion object {
        const val MAX_WAITING = 64

        /** The app's one owner of the pasteboard's files (the pasteboard is app-wide data). */
        val shared: FutaberPasteboardFiles by lazy { FutaberPasteboardFiles() }
    }
}
