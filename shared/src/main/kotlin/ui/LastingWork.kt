package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.util.launchAlwaysCleaning as launchCleaningOnAnyEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Work a person asked for that ends even when what asked goes away: the screen or the dialog it was asked from, the
 * whole mode (a mode switch), the activity (backed out of). A send, a save, an export, a restore run here; work that only
 * shows something (a scroll, a notice, an animation) stays on the screen's own scope.
 *
 * Its lifetime is the process's: it is made only in this file (the constructor is private), so a screen's
 * `rememberCoroutineScope()` can never be passed where lasting work is asked for (`LastingWorkArchitectureTest`).
 * Before, every "lasting" or "long-running" scope of the four modes was such a screen scope, made at the mode's root or
 * on a screen, and a mode switch, a closed dialog or a screen left stopped the send or the save half way.
 *
 * A failure that no one catches is logged, not thrown into the process. Each [launch] is its own work: what a second
 * ask does (refused while a send is in flight, saves one at a time on their queue) is the operation's own rule.
 * A tap that answers on the screen after the work (a notice) is still shown only while the screen is there.
 */
class LastingWork private constructor(private val scope: CoroutineScope) {
    /** For the helpers that launch on a scope (`launchCompatScreenAction` and the like): the lasting scope itself. */
    val asScope: CoroutineScope get() = scope

    fun launch(
        context: CoroutineContext = EmptyCoroutineContext,
        start: CoroutineStart = CoroutineStart.DEFAULT,
        block: suspend CoroutineScope.() -> Unit,
    ): Job = scope.launch(context, start, block)

    /** [launchAlwaysCleaning] on the lasting scope: [cleanUp] runs once however the work ends, also cancelled before it started. */
    fun launchAlwaysCleaning(
        context: CoroutineContext = EmptyCoroutineContext,
        cleanUp: (Job) -> Unit,
        block: suspend CoroutineScope.() -> Unit,
    ): Job = scope.launchCleaningOnAnyEnd(context, cleanUp, block)

    fun <T> async(
        context: CoroutineContext = EmptyCoroutineContext,
        start: CoroutineStart = CoroutineStart.DEFAULT,
        block: suspend CoroutineScope.() -> T,
    ): Deferred<T> = scope.async(context, start, block)

    companion object {
        /** The process's lasting work. */
        val process: LastingWork by lazy { LastingWork(processLastingScope) }

        /** Tests only: lasting work on the test's own scope, so the test can wait for it and see its failures. */
        @androidx.annotation.VisibleForTesting
        fun onTheTestsScope(scope: CoroutineScope): LastingWork = LastingWork(scope)
    }
}

/**
 * The process's lasting scope: it lives as long as the process, and no one ends it. On the main thread, as the screens'
 * own scopes were (the work it starts switches to its own threads); `Dispatchers.Main`, not `.immediate`, which a
 * process without a main looper (a unit test) cannot even name. A Compose test does not run this scope's work (its
 * main dispatcher is its own): a test whose screen starts lasting work gives the screen its own, through
 * [LocalLastingWork].
 */
private val processLastingScope = CoroutineScope(
    SupervisorJob() + Dispatchers.Main + CoroutineName("lasting work") +
        CoroutineExceptionHandler { _, failure -> Logger.e("LastingWork", "Lasting work failed", failure) }
)

/** The lasting work screens launch on; tests provide [LastingWork.onTheTestsScope]. */
val LocalLastingWork = staticCompositionLocalOf { LastingWork.process }

/** The lasting work of this composition. */
@Composable
fun rememberLastingWork(): LastingWork = LocalLastingWork.current

/**
 * [com.valoser.futacha.shared.util.LatestChanges.start] on [lastingWork]: the change ends even when the screen that asked
 * for it goes, and is still dropped when a newer change of its key was asked for first.
 */
internal fun <K : Any> com.valoser.futacha.shared.util.LatestChanges<K>.startOn(
    lastingWork: LastingWork,
    request: com.valoser.futacha.shared.util.ChangeRequest<K>,
    @com.valoser.futacha.shared.util.OutlivesTheScreen change: suspend (com.valoser.futacha.shared.util.ChangeCommit) -> Unit,
): Job? = start(lastingWork.asScope, request, change)
