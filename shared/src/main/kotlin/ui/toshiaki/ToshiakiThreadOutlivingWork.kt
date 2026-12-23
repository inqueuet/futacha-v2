package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Work started from the thread screen that must not stop when the screen goes: 削除, del, そうだね and NG/画像NG
 * registration (audit2 S17C-02). They ran in the screen's own scope, so Back right after 送信 cancelled them part way
 * (the local snapshot update and saveThreadSnapshot were skipped, and possibly the request itself).
 *
 * [workScope] is the workspace's long-running scope. A result is shown on the screen's message line while the
 * screen is there ([screenShown]), otherwise as a workspace notice.
 */
internal class ToshiakiThreadOutlivingWork(
    private val workScope: com.valoser.futacha.shared.ui.LastingWork,
    private val showOnScreen: (String) -> Unit,
    private val showNotice: (String) -> Unit
) {
    @Volatile var screenShown: Boolean = true

    fun report(message: String) {
        if (screenShown) showOnScreen(message) else showNotice(message)
    }

    /** A request: runs in [workScope], so leaving the screen does not cancel it. */
    fun launch(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Job = workScope.launch { block() }

    /**
     * A store write (with the request before it, if any): runs in [workScope] and is not cancelled part way, so what was
     * sent is also written. A failure is logged and reported with [userMessage].
     */
    fun launchStore(operation: String, userMessage: String, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Job = workScope.launch {
        runSuspendCatchingPreservingCancellation { withContext(NonCancellable) { block() } }
            .onFailure { failure ->
                Logger.e("CompatibilityThread", "$operation failed", failure)
                report("$userMessage: ${failure.message.orEmpty()}")
            }
    }
}
