package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.network.PostKind
import com.valoser.futacha.shared.network.PostResultUnknownException
import com.valoser.futacha.shared.repo.aimoge.AimogeUnconfirmedWriteException

/**
 * How a post that was not accepted ended, sorted once from its failure by [postFailureOf]. Every mode's screen shows a
 * failed post through it, with no else (PostResultArchitectureTest lists the post entries of the four modes).
 */
sealed interface PostFailure {
    val error: Throwable

    /** The site said no, or the post never left (a check or the preparation before sending): the mode's own words. */
    data class Refused(override val error: Throwable) : PostFailure

    /**
     * Sent, and whether the site took it is not known: never sent again by itself, the draft stays, and [shown] says
     * to look before sending again, never that it failed.
     */
    data class Unknown(override val error: Throwable, val shown: String) : PostFailure
}

internal const val FUTABA_REPLY_RESULT_UNKNOWN_MESSAGE = "投稿されたか分かりません。スレを更新して確かめてください"
internal const val FUTABA_NEW_THREAD_RESULT_UNKNOWN_MESSAGE = "スレが立ったか分かりません。カタログを更新して確かめてください"

private const val POST_FAILURE_CAUSE_DEPTH = 16

/**
 * [error] sorted: a [PostResultUnknownException] (Futaba) or an [AimogeUnconfirmedWriteException] (あいもげ, which keeps its
 * own words: its resend is safe, it sends the same request id) anywhere in its causes is [PostFailure.Unknown]; anything
 * else is [PostFailure.Refused]. The modes wrap a failure in their own exceptions, so the causes are followed.
 */
fun postFailureOf(error: Throwable): PostFailure {
    for (cause in generateSequence(error) { it.cause }.take(POST_FAILURE_CAUSE_DEPTH)) {
        when (cause) {
            is PostResultUnknownException -> return PostFailure.Unknown(
                error,
                when (cause.kind) {
                    PostKind.Reply -> FUTABA_REPLY_RESULT_UNKNOWN_MESSAGE
                    PostKind.NewThread -> FUTABA_NEW_THREAD_RESULT_UNKNOWN_MESSAGE
                },
            )
            is AimogeUnconfirmedWriteException -> return PostFailure.Unknown(error, cause.message.orEmpty())
            else -> Unit
        }
    }
    return PostFailure.Refused(error)
}

/** The words a failed post shows: [refused]'s for a refusal, the unknown result's own for an unknown one. */
internal fun postFailureMessage(error: Throwable, refused: (Throwable) -> String): String = when (val failure = postFailureOf(error)) {
    is PostFailure.Refused -> refused(failure.error)
    is PostFailure.Unknown -> failure.shown
}
