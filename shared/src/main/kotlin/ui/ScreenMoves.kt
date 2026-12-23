package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The moves of one mode's screen (what it shows: a board, a thread, an offline page, a panel), in the order the person
 * made them.
 *
 * - A move made at once is a write of a screen state made with [movedBy]: the write itself calls [moved].
 * - A move that has to load first (a saved thread, an MHT file, a thread opened from a link) is asked for when the
 *   person taps ([open]). Its page is shown only while no later move was made, and asking stops the open under way
 *   before it. So a slow open never replaces the screen the person went to since.
 * - A move whose work must run to its end whatever comes later (a tab or a board written to the store first) takes a
 *   ticket when the person taps ([ask]), or, when the app itself decides to move (a notice of what changed in an
 *   update), when it decides ([sinceNow]). The work runs on; only its move is dropped after a later move
 *   ([showIfLatest]).
 *
 * What each guarantees:
 * - Main thread only: [moved], [open] and the check before [open]'s show run there (the scope given to [open] is a
 *   screen's, on the main dispatcher), so a check and its show are never split by a move.
 * - Cancellation: an open stopped by a later move, or by its scope, hands nothing on (neither the page nor the
 *   failure). Its own clean-up (`finally` in its load) runs as usual.
 * - A failure of the load reaches `failed` on the same terms as a page: after a later move it is moot and dropped,
 *   since the person is no longer waiting for that page.
 *
 * Keep one for as long as the mode's screen state (in the mode's own state holder), not per panel: a panel that closes
 * and opens again still finds the earlier opens stale. ScreenMovesArchitectureTest fails a write of a listed screen
 * state in a launched block, where it could land after a later move.
 */
@Stable
class ScreenMoves {
    // Written on the main thread only; read from a store write's thread too ([isLatest]).
    @Volatile private var number = 0L
    private var running: Job? = null

    /**
     * A move asked for now by the person, whose work runs to its end: earlier opens are stale (as with [moved]); the
     * ticket shows its move through [showIfLatest] only while no later move was made.
     */
    fun ask(): ScreenMove {
        moved()
        return ScreenMove(this, number)
    }

    /**
     * A ticket for a move the app decides on now (not the person): it shows only while no move was made since, and it
     * makes nothing stale.
     */
    fun sinceNow(): ScreenMove = ScreenMove(this, number)

    /**
     * Runs [show] (a move) only when [move] is this holder's and no move was made since it was taken; true when it ran.
     * On the main thread, so the check and the move are one step.
     */
    fun showIfLatest(move: ScreenMove, show: () -> Unit): Boolean {
        if (!isLatest(move)) return false
        show()
        return true
    }

    /**
     * Whether no move was made since [move] was taken. For the write that comes before the move and also says what is
     * selected (the store's openTab): the screen follows the store, so a slow open that selected its tab there took the
     * thread the person had gone to off the screen, and [showIfLatest] refused too late.
     */
    fun isLatest(move: ScreenMove): Boolean = move.holder === this && move.number == number

    /** A move made at once: every open still loading is stale and stops. */
    fun moved() {
        number++
        running?.cancel()
        running = null
    }

    /**
     * A move that loads first, asked for now: the open under way stops. [load] runs on [scope]. Its page goes to [show],
     * or its failure to [failed], only while this is still the newest move; then [show]'s own writes of screen states
     * are moves after it, as any other.
     */
    fun <T> open(scope: CoroutineScope, load: suspend () -> T, failed: (Throwable) -> Unit, show: (T) -> Unit): Job {
        moved()
        val mine = number
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = runSuspendCatchingPreservingCancellation { load() }
            if (number != mine) return@launch
            // The show's own writes are moves: they must not stop the job that makes them.
            running = null
            result.fold(show, failed)
        }
        running = job
        job.start()
        return job
    }
}

/** A ticket of [ScreenMoves.ask] or [ScreenMoves.sinceNow]: only its holder makes one, and only its holder takes it. */
class ScreenMove internal constructor(internal val holder: ScreenMoves, internal val number: Long)

/**
 * This state, as one whose every change is a move of [moves]: a write of a different value calls [ScreenMoves.moved]
 * before it is made, so an open still loading can no longer replace what the person went to. Writing the value it
 * already has is no move.
 */
fun <T> MutableState<T>.movedBy(moves: ScreenMoves): MutableState<T> = MovingState(this, moves)

/** [movedBy], remembered for this state and [moves] (a state from `rememberSaveable` in a composable). */
@Composable
fun <T> MutableState<T>.rememberMovedBy(moves: ScreenMoves): MutableState<T> = remember(this, moves) { movedBy(moves) }

private class MovingState<T>(private val inner: MutableState<T>, private val moves: ScreenMoves) : MutableState<T> {
    override var value: T
        get() = inner.value
        set(next) {
            if (next != inner.value) moves.moved()
            inner.value = next
        }

    override fun component1(): T = value

    override fun component2(): (T) -> Unit = { value = it }
}
