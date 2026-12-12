package com.valoser.futacha

import kotlinx.coroutines.CancellationException

/**
 * Shows the new mode after a mode switch was saved. The switch is not undone from here: when starting the new root
 * fails, the next way is tried (the Application's relaunch after the launcher settles), and when that fails too,
 * [onUnshown] tells the user to start the app again. The pending thread link is left as the switch stored it, so the
 * next launch still opens it.
 */
internal class CommittedProfileRoot(
    /** Starts the new root from the Activity in front (the Activity is still started). */
    private val relaunchFromFront: (threadDeepLink: String?) -> Unit,
    /** Starts the new root from the Application once the launcher alias has settled. */
    private val scheduleRelaunch: (threadDeepLink: String?) -> Unit,
    private val finish: () -> Unit,
    private val onUnshown: (Throwable) -> Unit,
) {
    /** [fromFront]: the Activity is started and the switch changed no launcher alias. */
    fun show(fromFront: Boolean, threadDeepLink: String?) {
        val first = attempt { if (fromFront) relaunchFromFront(threadDeepLink) else scheduleRelaunch(threadDeepLink) }
            ?: return finish()
        val second = if (fromFront) attempt { scheduleRelaunch(threadDeepLink) } else first
        if (second == null) return finish()
        if (second !== first) first.addSuppressed(second)
        onUnshown(first)
    }

    /** The failure of [block], or null when it worked. */
    @Suppress("TooGenericExceptionCaught") // any failure to show the screen is reported; a cancellation is rethrown
    private inline fun attempt(block: () -> Unit): Throwable? = try {
        block()
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        failure
    }
}
