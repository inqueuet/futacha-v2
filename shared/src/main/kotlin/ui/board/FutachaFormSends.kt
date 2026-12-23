package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.valoser.futacha.shared.ui.picker.PostSendEnd
import com.valoser.futacha.shared.ui.picker.PostSendKey

/**
 * The sends of ふたちゃ's forms in this process, by form, with how each ended. A screen can be made again while its post
 * is on its way (the activity recreated, the mode changed and back): the send then ends in the state of a screen that is
 * gone, and the new one shows the sent text again, unsaid, ready to be posted twice. So the end is held here until a
 * form of that key took it: the screen the send began in, once it cleared itself, or the one made since, which is told
 * and is emptied when it still shows only what was sent ([FutachaSendEndTaken]).
 *
 * Kept whether or not the draft is kept in the store: the saved state brings the text back all the same. The ends nobody
 * took are few and bounded ([MAX_ENDS], the oldest go first).
 */
internal object FutachaFormSends {
    /** One send: the record of the screen it began in, and what it took from the form. */
    class Send(val from: FutachaSendRecord, val attempt: FutachaSendAttempt)

    /** How [send] ended; [notice] is what a screen made since says of it. */
    class Ended(val send: Send, val accepted: Boolean, val notice: String)

    private val running = mutableStateMapOf<PostSendKey, Send>()
    private val ended = mutableStateMapOf<PostSendKey, Ended>()
    private val order = ArrayDeque<PostSendKey>()

    /** Begins a send of [key]'s form; null when one runs already. A new send makes the end of an earlier one old. */
    fun begin(key: PostSendKey, from: FutachaSendRecord, attempt: FutachaSendAttempt): Send? = synchronized(this) {
        if (key in running) return null
        val send = Send(from, attempt)
        Snapshot.withMutableSnapshot {
            running[key] = send
            forget(key)
        }
        send
    }

    /** [send] ended. [end] null: cancelled (its record, when there is one, says so at the next opening). */
    fun end(key: PostSendKey, send: Send, end: PostSendEnd?, notice: String) = synchronized(this) {
        if (running[key] !== send) return@synchronized
        Snapshot.withMutableSnapshot {
            val _ = running.remove(key)
            if (end != null) {
                ended[key] = Ended(send, accepted = end == PostSendEnd.Accepted, notice = notice)
                order += key
                while (order.size > MAX_ENDS) forget(order.first())
            }
        }
    }

    fun running(key: PostSendKey): Send? = running[key]

    fun ended(key: PostSendKey): Ended? = ended[key]

    /** A form took [end]: nobody is told again. */
    fun taken(key: PostSendKey, end: Ended) = synchronized(this) {
        if (ended[key] === end) Snapshot.withMutableSnapshot { forget(key) }
    }

    private fun forget(key: PostSendKey) {
        val _ = ended.remove(key)
        val _ = order.remove(key)
    }

    /** Tests only: what a new process starts with. */
    internal fun asInANewProcessForTest() = synchronized(this) {
        Snapshot.withMutableSnapshot { running.clear(); ended.clear() }
        order.clear()
    }

    internal const val MAX_ENDS = 16
}

/** Told on a screen made again during its post, once the post went. */
internal const val FUTACHA_SENT_FROM_EARLIER_SCREEN_NOTICE = "送信中だった書き込みは送信できました"

/**
 * Takes the end of a send of [key]'s form ([FutachaFormSends]). [ready]: the form is filled (with its stored draft, when
 * one is kept), so what it shows can be compared with what was sent.
 */
@Composable
internal fun FutachaSendEndTaken(key: PostSendKey, form: FutachaDraftFormBinding, ready: () -> Boolean, onMessage: (String) -> Unit) {
    val latestReady by rememberUpdatedState(ready)
    val latestMessage by rememberUpdatedState(onMessage)
    LaunchedEffect(key, form) {
        snapshotFlow { FutachaFormSends.ended(key).takeIf { latestReady() }?.let { it to form.read() } }.collect { found ->
            val (end, fields) = found ?: return@collect
            val stillThere = end.accepted && end.send.attempt.isTextOf(fields)
            if (end.send.from === form.sendRecord) {
                // Its own screen tells and clears by itself; done once the form no longer shows what went.
                if (!stillThere || !fields.hasDraftContent()) FutachaFormSends.taken(key, end)
                return@collect
            }
            FutachaFormSends.taken(key, end)
            if (stillThere && fields.hasDraftContent()) form.restore(fields.copy(subject = "", comment = "", image = null))
            latestMessage(end.notice)
        }
    }
}
