package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Moves a list (or a grid) and goes on when the person's own finger has it: a finger on the list refuses the move, or
 * stops one under way, with a CancellationException, though the work that asked is not cancelled. Let through, it ended
 * that work: the cover over a thread that arrived during a drag stayed, and an auto-scroll stopped for good. False when
 * the finger kept the list: the person decides where it stands. The work's own cancellation goes on.
 */
@IgnorableReturnValue
internal suspend fun scrollUnlessHeld(scroll: suspend () -> Unit): Boolean =
    try {
        scroll()
        true
    } catch (@Suppress("SwallowedException") held: CancellationException) { // the finger's; the work's own is thrown below
        currentCoroutineContext().ensureActive()
        false
    }

/**
 * Moves a drawer (opens or closes it) before something else the person asked for, and goes on when a touch stops the
 * move: like a list's scroll it then ends with a CancellationException, and the thread, the board or the settings chosen
 * in the drawer never opened. The work's own cancellation goes on.
 */
@IgnorableReturnValue
internal suspend fun moveDrawerUnlessHeld(move: suspend () -> Unit): Boolean = scrollUnlessHeld(move)
