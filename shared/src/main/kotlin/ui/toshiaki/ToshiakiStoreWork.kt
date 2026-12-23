package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.LastingWork
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.OutlivesTheScreen
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.Job

/**
 * A store write a person asked for from a toshiaki screen (a setting, an NG rule, a board, a closed tab, a history
 * delete): it runs on the process's lasting work, so a mode switch, a closed dialog or a screen left never stops it
 * half way, and a failure is logged and told with its words ([defaultMessage] when the caller gave none). A load that
 * belongs to the screen runs on the screen's own scope instead and ends with it.
 *
 * Before, the app's and the catalog's writes ran on the screen's own scope, so leaving the mode or the catalog cut an NG
 * registration, a board edit or a closed tab's write short (the write was asked and never made). The store's writes a
 * person asks for are marked `@OutlivesTheScreen`, and Lint (`WorkOutlivingTheScreen`) fails one launched elsewhere.
 */
internal class ToshiakiStoreWork(
    val scope: LastingWork,
    private val tag: String,
    private val defaultMessage: String,
    private val tell: (String) -> Unit,
) : ToshiakiPersist {
    fun launchTold(operation: String, userMessage: String? = null, @OutlivesTheScreen block: suspend () -> Unit): Job = scope.launch {
        runSuspendCatchingPreservingCancellation { block() }.onFailure { failure ->
            Logger.e(tag, "$operation failed", failure)
            tell("${userMessage ?: defaultMessage}: ${failure.message.orEmpty()}")
        }
    }

    /** A write nobody pressed for (a scroll position, the tab shown last): its failure is logged only. */
    fun launchUnasked(operation: String, @OutlivesTheScreen block: suspend () -> Unit): Job = scope.launch {
        runSuspendCatchingPreservingCancellation { block() }.onFailure { failure -> Logger.e(tag, "$operation failed", failure) }
    }

    /**
     * Runs [block] on the lasting work and waits for it; a failure is logged only. A caller cancelled while it waits (an
     * effect restarted, a loop left with its screen) stops waiting, and the write goes on.
     */
    override suspend fun persist(operation: String, @OutlivesTheScreen block: suspend () -> Unit) {
        scope.async {
            runSuspendCatchingPreservingCancellation { block() }.onFailure { failure -> Logger.e(tag, "$operation failed", failure) }
        }.await()
    }
}

/** A store write the app makes itself while a screen runs (a patrol's timestamps, a visit): it waits for the write, and the write outlives the wait. */
internal fun interface ToshiakiPersist {
    suspend fun persist(operation: String, @OutlivesTheScreen block: suspend () -> Unit)
}
