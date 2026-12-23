package com.valoser.futacha.shared.network

/** What a post was: a reply in a thread, or a new thread. */
enum class PostKind { Reply, NewThread }

/**
 * A Futaba post that was sent, or may have been, whose result is not known: no answer came, the connection was cut,
 * the answer could not be read, or it said neither yes nor no (a server error, or a page with neither a success nor a
 * refusal). The site may have taken it, so it is never sent again by itself and never shown as a failure that invites a
 * resend; the draft stays. Its [message] is the one the post gave before (for logs). Screens tell it by its type, through
 * [com.valoser.futacha.shared.ui.board.postFailureOf], never by its words.
 */
class PostResultUnknownException(
    val kind: PostKind,
    message: String,
    cause: Throwable? = null,
    statusCode: Int? = null,
    serverBody: String? = null,
) : NetworkException(message, statusCode, cause, serverBody)

/**
 * A deletion, a del request or a vote that was sent, or may have been, whose result is not known (Futaba and あいもげ).
 * Never told as "could not be sent". Screens tell it by this type ([actionResultIsUnknown]), never by its words.
 */
class ActionResultUnknownException(
    message: String,
    cause: Throwable? = null,
    statusCode: Int? = null,
    serverBody: String? = null,
) : NetworkException(message, statusCode, cause, serverBody)

private const val ACTION_CAUSE_DEPTH = 16

/** Whether [error], or one of its causes, is an action whose result is not known. */
fun actionResultIsUnknown(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(ACTION_CAUSE_DEPTH).any { it is ActionResultUnknownException }
