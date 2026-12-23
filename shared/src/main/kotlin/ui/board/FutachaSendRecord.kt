package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult
import com.valoser.futacha.shared.ui.picker.PostNotSent
import com.valoser.futacha.shared.ui.picker.PostSendEnd
import com.valoser.futacha.shared.ui.picker.PostSendKey
import com.valoser.futacha.shared.ui.picker.PostSendMarks
import com.valoser.futacha.shared.ui.picker.PostSendRun
import com.valoser.futacha.shared.ui.picker.asPostSendEnd

/**
 * Where a ふたちゃ screen's send is recorded ([PostSendMarks]), as every mode's is. Held by the screen; the form's draft
 * persistence fills it while it keeps that form's draft (the store and the form's key), and empties it when it stops.
 * Without it the send goes unrecorded: no draft comes back after a kill, and nothing would read the record.
 *
 * Before, the persistence wrote ふたちゃ's mark by watching the form, through its draft queue: the request went without
 * waiting for it (or with none while the stored draft was still read), the mark went as soon as the send ended (an
 * unknown result included, and before the emptied draft was written), and a screen made anew during the send removed
 * it under the send.
 */
@androidx.compose.runtime.Stable
internal class FutachaSendRecord {
    private class Target(val marks: PostSendMarks?, val key: PostSendKey)

    @Volatile
    private var target: Target? = null

    /** The form is [key]'s (null: its screen is gone); its draft is kept in [marks]' store, or nowhere (null). */
    fun keptBy(marks: PostSendMarks?, key: PostSendKey?) {
        target = key?.let { Target(marks, it) }
    }

    /** Sends [attempt] through [send], which throws its failures, under the record when there is one: an answer was taken. */
    suspend fun <T> whileSendingAnswered(attempt: FutachaSendAttempt, send: suspend () -> T): PostSendRun<T> =
        recorded(attempt, endOf = { PostSendEnd.Accepted to "" }, send)

    /** Sends [attempt] through [send] under the record, when there is one; [failureNotice] is its failure in the form's words. */
    suspend fun <T> whileSending(
        attempt: FutachaSendAttempt,
        failureNotice: (Throwable) -> String,
        send: suspend () -> ThreadActionRunResult<T>,
    ): PostSendRun<ThreadActionRunResult<T>> =
        recorded(attempt, endOf = { it.asPostSendEnd() to ((it as? ThreadActionRunResult.Failure)?.let { failed -> failureNotice(failed.error) }.orEmpty()) }, send)

    /**
     * The send under the record, and in the process's sends ([FutachaFormSends]), which a screen made again during it
     * reads. One send of a form at a time, with a record or without.
     */
    private suspend fun <T> recorded(attempt: FutachaSendAttempt, endOf: (T) -> Pair<PostSendEnd, String>, send: suspend () -> T): PostSendRun<T> {
        val kept = target ?: return PostSendRun.Sent(send())
        val own = FutachaFormSends.begin(kept.key, this, attempt) ?: return PostSendRun.NotSent(PostNotSent.AlreadySending)
        var end: Pair<PostSendEnd, String>? = null
        try {
            val run = if (kept.marks == null) PostSendRun.Sent(send()) else kept.marks.whileSending(kept.key, endOf = { endOf(it).first }, send = send)
            end = when (run) {
                is PostSendRun.Sent -> endOf(run.value)
                is PostSendRun.NotSent -> null
            }
            return run
        } finally {
            FutachaFormSends.end(kept.key, own, end?.first, end?.second.orEmpty().ifEmpty { FUTACHA_SENT_FROM_EARLIER_SCREEN_NOTICE })
        }
    }
}

/**
 * Sends through [send], which throws its failures, under the record when there is one; a send the record refused throws
 * [FutachaPostNotSentException] (nothing went).
 */
internal suspend fun <T> FutachaSendRecord.whileSendingThrowing(attempt: FutachaSendAttempt, send: suspend () -> T): T =
    when (val run = whileSendingAnswered(attempt, send)) {
        is PostSendRun.Sent -> run.value
        is PostSendRun.NotSent -> throw FutachaPostNotSentException(run.why.shown)
    }

/** A send the record refused: nothing went, and the form shows why ([com.valoser.futacha.shared.ui.picker.PostNotSent.shown]). */
internal fun <T> PostSendRun<ThreadActionRunResult<T>>.orNotSent(): ThreadActionRunResult<T> = when (this) {
    is PostSendRun.Sent -> value
    is PostSendRun.NotSent -> ThreadActionRunResult.Failure(FutachaPostNotSentException(why.shown))
}

/** Nothing was sent; [message] says why. */
internal class FutachaPostNotSentException(message: String) : IllegalStateException(message)
