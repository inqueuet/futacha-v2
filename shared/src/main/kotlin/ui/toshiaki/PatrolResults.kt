@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.WorkQueueFull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * The patrol results a screen shows and the deletes made from them, the same in every mode.
 *
 * - **One writer of the list.** [show] is its only collector: the list comes from [ToshiakiExternalWatcher.observe]
 *   through `flatMapLatest` on [reload]s, so an older read never replaces a newer one (a reload, or a switch of the
 *   source, drops the older read's answer). Before, each reload was a launch of its own, and a slow read made before a
 *   delete could put the deleted row back after the read made after it.
 * - **The app's own results follow the store**, a result passing its 7 days and a delete from the watch included, with
 *   no reload.
 * - **What a delete said ([notice]) is apart from what the list says**: a read that ends after a failed delete does not
 *   erase the failure. It stays until the next delete.
 * - **Deletes name what was shown** ([ShownPatrolResult]), one at a time in the order asked, on a [WorkQueue] (no lock
 *   is held while another app or the database is asked). A delete asked is sent and its answer told even when the
 *   screen that asked goes away meanwhile; at most [MAX_WAITING_DELETES] wait, and one more is told as refused.
 */
@Stable
internal class PatrolResults(
    private val watcher: ToshiakiExternalWatcher,
    deleteDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    /** The list to show; null before the first read. */
    var snapshot by mutableStateOf<ToshiakiExternalWatcherSnapshot?>(null)
        private set

    /** What the last delete said, when it did not delete; null after one that did. */
    var notice by mutableStateOf<String?>(null)
        private set

    private val reloads = MutableStateFlow(0)
    private val deletes = WorkQueue("patrol-deletes", MAX_WAITING_DELETES, deleteDispatcher)

    /** Reads the list again (にじろぐ has no change notice; the app's own list needs none). */
    fun reload() {
        reloads.update { it + 1 }
    }

    /** Shows the list while it runs: call from one place for each [PatrolResults]. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun show() {
        reloads.flatMapLatest { watcher.observe() }.collect { read ->
            snapshot = read.getOrElse { failure ->
                ToshiakiExternalWatcherSnapshot(message = failure.message ?: "巡回結果を取得できませんでした")
            }
        }
    }

    /**
     * Deletes [shown] (a row of [snapshot]) and reads the list again. Its answer is [notice], which the screen shows, and
     * whether the row was deleted (a row swiped away is put back when it was not).
     */
    suspend fun delete(shown: ShownPatrolResult): Boolean = deleting { watcher.delete(shown) }

    /** "すべて削除" of [shown], the rows a list showed that can be named, and no more. Its answer is [notice]. */
    suspend fun deleteShown(shown: List<ShownPatrolResult>) {
        // Told by [notice]; the list is read again, and no row waits on the answer.
        val _ = deleting { watcher.deleteShown(shown) }
    }

    private suspend fun deleting(block: suspend () -> Result<PatrolDeleteOutcome>): Boolean {
        val queued = deletes.run(WorkQueue.CallerCancel.FreeAtOnce) {
            // From here the source is asked, so its answer is told and the list read again whatever the screen does.
            commit {
                notice = null
                val answer = block()
                notice = patrolDeleteNotice(answer)
                reload()
                answer.getOrNull() == PatrolDeleteOutcome.Deleted
            }
        }
        // Refused before it was sent (too many waiting), or the work itself failed: told, as a failed delete is.
        queued.exceptionOrNull()?.let { failure ->
            notice = if (failure is WorkQueueFull) PATROL_DELETES_BUSY else patrolDeleteNotice(Result.failure(failure))
        }
        return queued.getOrNull() == true
    }

    private companion object {
        const val MAX_WAITING_DELETES = 16
    }

    /** A row the screen cannot name (にじろぐ gave it no key): told, and nothing is sent. */
    fun cannotName() {
        notice = "削除対象を確認できませんでした"
    }

    /** The rows of [snapshot] a "すべて削除" may name. */
    val deletable: List<ShownPatrolResult> get() = snapshot?.entries.orEmpty().mapNotNull { it.shown }
}

/** What a delete tells on the screen: nothing when it deleted. */
internal fun patrolDeleteNotice(answer: Result<PatrolDeleteOutcome>): String? = answer.fold(
    onSuccess = { outcome ->
        when (outcome) {
            PatrolDeleteOutcome.Deleted -> null
            PatrolDeleteOutcome.NothingDeleted -> "削除する結果が見つかりませんでした（すでに消えている可能性があります）"
        }
    },
    onFailure = { it.message ?: "削除できませんでした" }
)

/** The patrol results of [store] for one screen, shown while [active]. */
@Composable
internal fun rememberPatrolResults(watcher: ToshiakiExternalWatcher, active: Boolean = true): PatrolResults {
    // The screen's own watcher, never a second one over the same store (a second recomposed with every screen and could
    // drift from the one the screen opens and sets).
    val results = remember(watcher) { PatrolResults(watcher) }
    LaunchedEffect(results, active) { if (active) results.show() }
    return results
}

internal const val PATROL_DELETES_BUSY = "削除の待ちが多すぎるため、受け付けませんでした"
