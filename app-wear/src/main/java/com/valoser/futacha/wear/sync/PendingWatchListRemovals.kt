package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchList
import com.valoser.futacha.shared.watch.WatchListItem
import com.valoser.futacha.shared.watch.WatchListKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** How long the watch waits for the phone's answer to a delete before it says none came. */
internal const val WATCH_LIST_REMOVE_ANSWER_WAIT_MILLIS = 20_000L
internal const val WATCH_LIST_NOT_REMOVED_NOTICE = "スマホで消せませんでした"
internal const val WATCH_LIST_NO_ANSWER_NOTICE = "スマホから答えがありません。一覧を確かめてください"

internal data class PendingWatchListRemoval(val commandId: String, val kind: WatchListKind, val key: String, val sentAtElapsedMillis: Long)

/** The items of [kind] in this list. */
internal fun WatchList.items(kind: WatchListKind): List<WatchListItem> = when (kind) {
    WatchListKind.WatchWordMatch -> watchWordMatches
    WatchListKind.Patrol -> patrol
}

/**
 * The watch's deletes waiting for the phone's answer. What the list shows is what the phone sent: an item stays in it,
 * marked as being removed, until a list from the phone leaves it out; the watch never hides it by itself. A delete ends
 * once: answered (removed, or not, which is said), not sent (said by the sender), or no answer in time (said).
 *
 * An item left out of a list is no answer: the phone leaves items out for the list's size and count and while it is
 * locked, so a delete waits on for its answer (a failure is then still said). Before, it ended there, and a failure
 * answered after an item was pushed out of the list was never said.
 */
internal class PendingWatchListRemovals {
    private val state = MutableStateFlow<List<PendingWatchListRemoval>>(emptyList())
    val pending: StateFlow<List<PendingWatchListRemoval>> = state.asStateFlow()

    fun isRemoving(kind: WatchListKind, key: String): Boolean = state.value.any { it.kind == kind && it.key == key }

    fun sent(removal: PendingWatchListRemoval) = state.update { it + removal }

    fun notSent(commandId: String) = state.update { pending -> pending.filterNot { it.commandId == commandId } }

    /** Applies a list from the phone (null: none); returns what to say. */
    fun answered(list: WatchList?): List<String> {
        val notices = mutableListOf<String>()
        state.update { pending ->
            notices.clear()
            pending.filter { removal ->
                val answer = list?.removeAnswers?.lastOrNull { it.commandId == removal.commandId }
                when {
                    answer != null -> {
                        if (!answer.removed) notices += WATCH_LIST_NOT_REMOVED_NOTICE
                        false
                    }
                    else -> true
                }
            }
        }
        return notices.distinct()
    }

    /** Ends the deletes sent at least [WATCH_LIST_REMOVE_ANSWER_WAIT_MILLIS] before [nowElapsedMillis]; returns what to say. */
    fun expire(nowElapsedMillis: Long): List<String> {
        var expired = false
        state.update { pending ->
            val (late, waiting) = pending.partition { nowElapsedMillis - it.sentAtElapsedMillis >= WATCH_LIST_REMOVE_ANSWER_WAIT_MILLIS }
            expired = late.isNotEmpty()
            waiting
        }
        return if (expired) listOf(WATCH_LIST_NO_ANSWER_NOTICE) else emptyList()
    }
}
