package com.valoser.futacha.shared.ui.picker

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import com.valoser.futacha.shared.classic.CLASSIC_SHARED_DATA_KEY_PREFIX
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.ui.awaitShown
import com.valoser.futacha.shared.ui.board.PostFailure
import com.valoser.futacha.shared.ui.board.postFailureOf
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The record of a post being sent, for every mode's form: the form that opens after the app ended says what may have
 * happened to the post, instead of giving its text back as if it had never gone.
 *
 * - [whileSending] goes only once the record says "sending" ([PostSendRun.NotSent] otherwise: nothing was sent). A
 *   record that cannot be written refuses the send once and lets the next press go without it, said to the person
 *   ([PostNotSent.NotRecorded]); a second send of the same form while one runs in this process is refused
 *   ([PostNotSent.AlreadySending]); a record left by an earlier process that was not seen yet is told first
 *   ([PostNotSent.LeftoverNotSeen]), and the next press goes.
 * - How the send ended decides what stays ([PostSendEnd]): refused, the record goes; not known whether the site took it
 *   (or cancelled while the request may have gone), it stays as "unknown"; taken, it says "accepted" until the form's
 *   draft of that post is cleared ([sentDraftCleared]). Before, the record went for every ending, and before the draft
 *   was cleared: a kill in between, or an unknown answer, gave the sent text back with nothing said.
 * - [leftover] reads at the opening what an earlier process left ([PostSendLeftover]); a read that fails is a type of its
 *   own, read again ([PostSendLeftoverNotice]), never "nothing". The record goes only when the person has seen it
 *   ([seen]).
 * - A record of a send running in this process, or of an accepted post whose draft this process is clearing, is not a
 *   leftover: the form opened again (a screen made anew) is not told, and the record is not removed under the send.
 *
 * One store transaction cannot hold the record with every mode's draft (ふたったー and ふたばー keep theirs as preference
 * rows, ふたちゃ through its draft queue). So nothing is decided by guessing at an opening: an "accepted" record is told,
 * and the text that came back is left to the person, never deleted on the record's word.
 *
 * The records are shared data: no backup carries them. ふたちゃ's keep the key its earlier versions wrote, so a record
 * left by them is read too ([PostSendKey.futacha]).
 */
internal class PostSendMarks(private val store: ClassicStore) {
    /**
     * Sends through [send] under the record of [key]. [endOf] says how a send that returned ended; one that threw is
     * sorted by [postFailureOf] (an unknown result keeps the record), and a cancel keeps it as unknown (the request may
     * have gone). A failure of [send] and a cancel go on to the caller after the record is written.
     */
    suspend fun <T> whileSending(key: PostSendKey, endOf: (T) -> PostSendEnd, send: suspend () -> T): PostSendRun<T> =
        PostSendsInThisProcess.withSend(key) { recordedAs ->
            when (recordedAs) {
                null -> return@withSend PostSendRun.NotSent(PostNotSent.AlreadySending)
                else -> Unit
            }
            when (val before = read(key)) {
                is StoredRecord.Present -> if (PostSendsInThisProcess.firstTellOfLeftover(key)) {
                    return@withSend PostSendRun.NotSent(PostNotSent.LeftoverNotSeen(before.leftover))
                }
                StoredRecord.Absent -> Unit
                StoredRecord.NotRead -> Unit // the write below says whether the store can be used
            }
            val recorded = write(key, POST_SEND_SENDING)
            if (!recorded && !PostSendsInThisProcess.takeUnrecordedPass(key)) {
                return@withSend PostSendRun.NotSent(PostNotSent.NotRecorded)
            }
            val value = try {
                runSuspendCatchingPreservingCancellation { send() }
            } catch (cancelled: CancellationException) {
                // settleAfterAnEnd tells its own failure; the cancel goes on whatever it answers.
                if (recorded) { val _ = withContext(NonCancellable) { runSuspendCatchingPreservingCancellation { settleAfterAnEnd(key, PostSendEnd.Unknown) } } }
                throw cancelled
            }.getOrElse { failure ->
                // The send's own failure goes on to the caller.
                if (recorded) settleAfterAnEnd(key, failure.asEnd())
                throw failure
            }
            if (recorded) settle(key, endOf(value))
            PostSendRun.Sent(value)
        }

    /**
     * The form's draft of [key]'s accepted post is cleared: the record goes. Called by each mode once its clear was
     * stored; a clear that failed (or a kill before it) leaves "accepted", told at the next opening.
     */
    suspend fun sentDraftCleared(key: PostSendKey) {
        if (PostSendsInThisProcess.takeAcceptedClear(key)) {
            val _ = write(key, null)
        }
    }

    /** What an earlier process left for [key]'s form, for the opening; nothing for a send this process still runs. */
    suspend fun leftover(key: PostSendKey): PostSendLeftover {
        if (PostSendsInThisProcess.holds(key)) return PostSendLeftover.None
        return when (val stored = read(key)) {
            is StoredRecord.Present -> stored.leftover
            StoredRecord.Absent -> PostSendLeftover.None
            StoredRecord.NotRead -> PostSendLeftover.NotRead
        }
    }

    /** The person saw [key]'s leftover: it goes, unless this process sends that form now or clears its draft. */
    suspend fun seen(key: PostSendKey) {
        if (!PostSendsInThisProcess.holds(key)) {
            val _ = write(key, null)
        }
    }

    /**
     * [settle] after a cancel or a failure, which goes on to the caller whatever the record does: a record that cannot be
     * written stays "sending" (each write logs its own failure), told at the next opening as a send that ended part way.
     */
    private suspend fun settleAfterAnEnd(key: PostSendKey, end: PostSendEnd) {
        withContext(NonCancellable) { runSuspendCatchingPreservingCancellation { settle(key, end) } }
            .onFailure { Logger.e(POST_SEND_MARK_TAG, "Failed to keep the record of a send that did not end well", it) }
    }

    private suspend fun settle(key: PostSendKey, end: PostSendEnd) = withContext(NonCancellable) {
        when (end) {
            PostSendEnd.Refused -> {
                val _ = write(key, null)
            }
            // The record stays: as "unknown" when that can be written, else as "sending", which says the same.
            PostSendEnd.Unknown -> {
                val _ = write(key, POST_SEND_UNKNOWN)
            }
            PostSendEnd.Accepted -> {
                PostSendsInThisProcess.awaitAcceptedClear(key)
                val _ = write(key, POST_SEND_ACCEPTED)
            }
        }
    }

    private suspend fun read(key: PostSendKey): StoredRecord =
        runSuspendCatchingPreservingCancellation { store.loadSharedData()[key.storageKey] }.fold(
            onSuccess = { value ->
                when (value) {
                    null -> StoredRecord.Absent
                    POST_SEND_UNKNOWN -> StoredRecord.Present(PostSendLeftover.Unknown)
                    POST_SEND_ACCEPTED -> StoredRecord.Present(PostSendLeftover.Accepted)
                    // "sending", and what earlier versions wrote ("1").
                    else -> StoredRecord.Present(PostSendLeftover.EndedMidSend)
                }
            },
            onFailure = { failure ->
                Logger.e(POST_SEND_MARK_TAG, "Failed to read the record of a send", failure)
                StoredRecord.NotRead
            },
        )

    /** Whether the store took it. A failure is logged; the callers decide what it means. */
    private suspend fun write(key: PostSendKey, value: String?): Boolean =
        runSuspendCatchingPreservingCancellation { store.saveSharedData(mapOf(key.storageKey to value)) }
            .onFailure { failure -> Logger.e(POST_SEND_MARK_TAG, "Failed to keep the record of a send", failure) }
            .isSuccess

    private sealed interface StoredRecord {
        data object Absent : StoredRecord
        data object NotRead : StoredRecord
        data class Present(val leftover: PostSendLeftover) : StoredRecord
    }
}

/** How a send ended, as the record keeps it. */
internal enum class PostSendEnd {
    /** The site said no, or nothing left: the record goes. */
    Refused,

    /** Whether the site took it is not known: the record stays. */
    Unknown,

    /** The site took it: the record says so until the form's draft of it is cleared. */
    Accepted,
}

/** A failure sorted as the post's own words sort it ([postFailureOf]). */
internal fun Throwable.asEnd(): PostSendEnd = when (postFailureOf(this)) {
    is PostFailure.Refused -> PostSendEnd.Refused
    is PostFailure.Unknown -> PostSendEnd.Unknown
}

/** A send that answers with [com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult]: a success was taken. */
internal fun com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult<*>.asPostSendEnd(): PostSendEnd = when (this) {
    is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Success -> PostSendEnd.Accepted
    is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Failure -> error.asEnd()
}

/** What [PostSendMarks.whileSending] did. */
internal sealed interface PostSendRun<out T> {
    data class Sent<T>(val value: T) : PostSendRun<T>
    data class NotSent(val why: PostNotSent) : PostSendRun<Nothing>
}

/** Why a send did not go: nothing was sent, and the form keeps its text. */
internal sealed interface PostNotSent {
    /** The record could not be written: the next press goes without it. */
    data object NotRecorded : PostNotSent

    /** The same form is being sent in this process (a screen made anew while the first send runs). */
    data object AlreadySending : PostNotSent

    /** An earlier process left a record the person has not seen: told now, and the next press goes. */
    data class LeftoverNotSeen(val leftover: PostSendLeftover) : PostNotSent

    /** The words the form shows. */
    val shown: String
        get() = when (this) {
            NotRecorded -> POST_SEND_NOT_RECORDED_MESSAGE
            AlreadySending -> POST_SEND_ALREADY_SENDING_MESSAGE
            is LeftoverNotSeen -> leftover.shown + POST_SEND_PRESS_AGAIN_SUFFIX
        }
}

/** What an earlier process left for a form. */
internal sealed interface PostSendLeftover {
    data object None : PostSendLeftover

    /** The record could not be read: read again, never taken for nothing. */
    data object NotRead : PostSendLeftover

    /** The app ended while the post was being sent. */
    data object EndedMidSend : PostSendLeftover

    /** The post went and whether the site took it is not known. */
    data object Unknown : PostSendLeftover

    /** The site took the post, and the app ended before the form's draft of it was cleared. */
    data object Accepted : PostSendLeftover

    /** The words for a leftover that is there (empty for [None] and [NotRead], which show nothing). */
    val shown: String
        get() = when (this) {
            None, NotRead -> ""
            EndedMidSend -> POST_SEND_UNKNOWN_NOTICE
            Unknown -> POST_SEND_RESULT_UNKNOWN_NOTICE
            Accepted -> POST_SEND_ACCEPTED_NOTICE
        }
}

/**
 * Which form a send belongs to, by the key its record is stored under. The send and the form's opening make it from the
 * same values.
 */
internal data class PostSendKey(val storageKey: String) {
    companion object {
        /** A form of [mode], by its board (as the mode names it) and thread (a new thread has none). */
        operator fun invoke(mode: String, board: String, threadId: String?): PostSendKey = PostSendKey(
            CLASSIC_SHARED_DATA_KEY_PREFIX + "sending." + mode + "." +
                (if (threadId == null) "build." else "reply.$threadId.") + board.trim().trimEnd('/')
        )

        /** ふたちゃ's form of [ownerKey]: the key its earlier versions wrote, so their records are read. */
        fun futacha(isReply: Boolean, ownerKey: String): PostSendKey = PostSendKey(
            CLASSIC_SHARED_DATA_KEY_PREFIX + "futacha.sending." + (if (isReply) "reply." else "build.") + ownerKey
        )
    }
}

/**
 * The sends of this process, by form (memory only: a kill forgets them, which is the point). One send of a form at a
 * time; the form is held from the send's start until its accepted record is cleared or the send ended otherwise.
 */
internal object PostSendsInThisProcess {
    private val lock = Any()
    private val sending = mutableSetOf<PostSendKey>()
    private val clearing = mutableSetOf<PostSendKey>()
    private val unrecordedPass = mutableSetOf<PostSendKey>()
    private val leftoverTold = mutableSetOf<PostSendKey>()

    /**
     * Runs [block] holding [key]'s send, given back once however it ends; [block] gets null when the form is sent
     * already (nothing is held then).
     */
    suspend fun <R> withSend(key: PostSendKey, block: suspend (held: Unit?) -> R): R {
        val held = synchronized(lock) { sending.add(key) }
        if (!held) return block(null)
        try {
            return block(Unit)
        } finally {
            synchronized(lock) { sending.remove(key) }
        }
    }

    fun holds(key: PostSendKey): Boolean = synchronized(lock) { key in sending || key in clearing }

    /** Whether a leftover of [key] is told now (once per process; the next press goes). */
    fun firstTellOfLeftover(key: PostSendKey): Boolean = synchronized(lock) { leftoverTold.add(key) }

    /** Whether a send refused for its record once may go without it now (the pass is used up). */
    fun takeUnrecordedPass(key: PostSendKey): Boolean = synchronized(lock) {
        if (unrecordedPass.remove(key)) true else {
            unrecordedPass.add(key)
            false
        }
    }

    /** Whether [key]'s accepted send waits for its draft to be cleared. */
    fun awaitsDraftClear(key: PostSendKey): Boolean = synchronized(lock) { key in clearing }

    fun awaitAcceptedClear(key: PostSendKey) = synchronized(lock) { val _ = clearing.add(key) }

    /** Whether [key] was waiting for its draft to be cleared (it no longer is). */
    fun takeAcceptedClear(key: PostSendKey): Boolean = synchronized(lock) { clearing.remove(key) }

    /** Tests only: what a new process starts with. */
    internal fun asInANewProcessForTest() = synchronized(lock) {
        sending.clear()
        clearing.clear()
        unrecordedPass.clear()
        leftoverTold.clear()
    }
}

/** Told when a form opens whose send was in flight when the app ended: it may have been posted. */
internal const val POST_SEND_UNKNOWN_NOTICE =
    "前回はこの書き込みを送っている途中で終わりました。送れたかどうかをスレで確かめてから送ってください"

/** Told when a form opens whose last send got no answer that said whether it was taken. */
internal const val POST_SEND_RESULT_UNKNOWN_NOTICE =
    "前回のこの書き込みは、送れたか分かりませんでした。スレで確かめてから送ってください"

/** Told when a form opens whose last send was taken, and its text came back because the app ended before it was cleared. */
internal const val POST_SEND_ACCEPTED_NOTICE =
    "前回のこの書き込みは送信できています。下書きを消す前にアプリが終わったため、送った文章が残っています"

internal const val POST_SEND_NOT_RECORDED_MESSAGE =
    "送信中の記録を残せなかったので送りませんでした。もう一度押すと、記録なしで送ります"

internal const val POST_SEND_ALREADY_SENDING_MESSAGE = "この書き込みはまだ送信中です。終わってから確かめてください"

private const val POST_SEND_PRESS_AGAIN_SUFFIX = "（もう一度押すと送ります）"

private const val POST_SEND_SENDING = "sending"
private const val POST_SEND_UNKNOWN = "unknown"
private const val POST_SEND_ACCEPTED = "accepted"
private const val POST_SEND_MARK_TAG = "PostSendMarks"

/** How long the opening waits before it reads a record again that it could not read (doubling, up to the last). */
private val POST_SEND_READ_AGAIN_MILLIS = listOf(1_000L, 2_000L, 5_000L, 15_000L, 30_000L)

/**
 * At the opening of [key]'s form: what an earlier process left for it, in a window of its own above the form (a sheet in
 * a dialog included), until the person presses OK; only then does the record go. A record that could not be read is
 * read again while the form is open. Every mode's form calls it with the key its send uses.
 */
@androidx.compose.runtime.Composable
internal fun PostSendLeftoverNotice(store: ClassicStore?, key: PostSendKey?) {
    var shown by androidx.compose.runtime.remember(store, key) {
        androidx.compose.runtime.mutableStateOf<PostSendLeftover>(PostSendLeftover.None)
    }
    val lasting = com.valoser.futacha.shared.ui.rememberLastingWork()
    // Read again only while the screen is shown: a record that could not be read is not retried in the background.
    val screenShown = com.valoser.futacha.shared.ui.rememberScreenShown()
    androidx.compose.runtime.LaunchedEffect(store, key) {
        if (store == null || key == null) return@LaunchedEffect
        var tries = 0
        while (true) {
            screenShown.awaitShown()
            when (val read = PostSendMarks(store).leftover(key)) {
                PostSendLeftover.NotRead -> delay(POST_SEND_READ_AGAIN_MILLIS[minOf(tries++, POST_SEND_READ_AGAIN_MILLIS.lastIndex)])
                else -> {
                    shown = read
                    return@LaunchedEffect
                }
            }
        }
    }
    val showing = shown
    if (showing.shown.isNotEmpty() && store != null && key != null) {
        com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = {},
                title = {
                    androidx.compose.material3.Text(if (showing == PostSendLeftover.Accepted) POST_SEND_ACCEPTED_TITLE else POST_SEND_UNKNOWN_TITLE)
                },
                text = { androidx.compose.material3.Text(showing.shown) },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        modifier = androidx.compose.ui.Modifier.testTag(POST_SEND_UNKNOWN_OK_TAG),
                        onClick = {
                            shown = PostSendLeftover.None
                            // Outlives the form: the record goes once seen, also when the form closes at once.
                            val _ = lasting.launch { PostSendMarks(store).seen(key) }
                        }
                    ) { androidx.compose.material3.Text("OK") }
                }
            )
        }
    }
}

internal const val POST_SEND_UNKNOWN_TITLE = "送れたか分かりません"
internal const val POST_SEND_ACCEPTED_TITLE = "送信済みです"
internal const val POST_SEND_UNKNOWN_OK_TAG = "post-send-unknown-ok"
