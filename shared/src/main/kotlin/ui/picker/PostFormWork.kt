package com.valoser.futacha.shared.ui.picker

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.util.ChangeRequest
import com.valoser.futacha.shared.util.LatestChanges
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** The pieces of a post form that work the person started may still change after they asked for it. */
enum class PostFormPiece {
    /** The attachment, with what goes along with it (the あいもげ 2nd and 3rd pictures, the あぷ小 uploads of a several-picture pick). */
    ATTACHMENT,

    /** An あぷ小 upload picked on its own: its file name goes into the body. */
    UPLOAD,
}

/** One piece of one post form: [form] names the draft (mode, board, thread or a new thread). */
data class PostFormSlot(val form: String, val piece: PostFormPiece)

/**
 * The requests of every post form, kept as long as the drafts (a top-level value, PickerReadArchitectureTest): a form
 * closed and opened again, or a mode that changed, still finds its earlier requests stale.
 */
internal val postFormChanges = LatestChanges<PostFormSlot>()

/**
 * How often each piece was changed by the person ([PostFormWork.commitNow]: a picture attached, cleared, reset). A
 * picture brought back on its own (KeptAttachment) goes in only while this has not moved: a cleared form looks like one
 * that waits for its picture. A picker opened and left without a choice changes nothing, and does not count.
 */
internal val postFormCommits = androidx.compose.runtime.mutableStateMapOf<PostFormSlot, Long>()

/**
 * What the person saw when they were asked to confirm a send: the form's [PostFormWork.version] then. The send goes only
 * while the form is as confirmed ([PostFormWork.isAsConfirmed]).
 */
@JvmInline
value class PostFormConfirmation internal constructor(internal val version: Long)

/**
 * The work on one post form's attachment and uploads, with the one rule every entry follows:
 *
 * - **A change is asked for when the person acts** ([ask]): a picker opens (one picture, several, a video, あぷ小), a
 *   shared or pasted picture is taken, the attachment is removed, the form is reset, a compression is accepted, a
 *   drawing is saved. Asking makes every earlier request of the same piece stale and stops its work under way.
 * - **Only the newest request changes the form** ([start], [commitNow]): an earlier, slower read or conversion that ends
 *   after a newer choice is dropped, so it never takes the newer one's place, nor brings back what was removed, nor
 *   decides where a several-picture pick goes by a picture that came after it was opened.
 * - **The form is at work** ([isWorking]) from the moment a picker's file comes back until the change ends, its read
 *   included: a send waits for it (a send pressed while the file was still read went with the picture before, or none).
 * - **A send confirms what it sends** ([confirmation], [isAsConfirmed]): every request and every commit moves
 *   [version], so a confirmation opened before a change no longer sends.
 *
 * The requests live in [postFormChanges] (as long as the drafts); this object only follows the work started from one
 * form on screen, all of which runs in that form's own scope and so never outlives it.
 */
@Stable
class PostFormWork internal constructor(val form: String) {
    private val under = mutableStateListOf<Job>()

    /** Moves on every request asked and every change committed. */
    var version by mutableLongStateOf(0L)
        private set

    /** True while a change of this form is under way (a file being read, a picture converted, an upload). */
    val isWorking: Boolean get() = under.isNotEmpty()

    /** A new change of [piece], asked for now (the person acted): earlier requests of it are stale. */
    fun ask(piece: PostFormPiece = PostFormPiece.ATTACHMENT): ChangeRequest<PostFormSlot> {
        version++
        return postFormChanges.ask(PostFormSlot(form, piece))
    }

    /** Whether [request] is still the newest asked for its piece of this form. */
    fun isLatest(request: ChangeRequest<PostFormSlot>): Boolean =
        request.key.form == form && postFormChanges.isLatest(request)

    /** [request] as a picker's purpose: it is kept with the wait for the other app and comes back with the file. */
    fun purpose(request: ChangeRequest<PostFormSlot>): String = postFormChanges.encode(request)

    /**
     * The request a picker's [purpose] carried, or null after [lost] (another form's, an ended process's, none): the file
     * came back but cannot be taken, and the person who chose it is told ([POST_FORM_PICK_LOST]), never left waiting.
     */
    fun request(purpose: String?, piece: PostFormPiece = PostFormPiece.ATTACHMENT, lost: () -> Unit): ChangeRequest<PostFormSlot>? =
        postFormChanges.decode(PostFormSlot(form, piece), purpose) ?: run { lost(); null }

    /**
     * Runs [change] on [scope] for [request], counted in [isWorking] until it ends however it ends (an answer, a failure,
     * a cancel before it began). Null, and nothing runs, when a newer request was asked or this one was started already.
     * [change] commits through [commitNow].
     */
    fun start(scope: CoroutineScope, request: ChangeRequest<PostFormSlot>, change: suspend () -> Unit): Job? {
        if (request.key.form != form) return null
        val job = postFormChanges.start(scope, request) { change() } ?: return null
        under += job
        job.invokeOnCompletion { under.remove(job) }
        return job
    }

    /**
     * A new change of the attachment that answers how it ended: true once [take] made its file the attachment. The change
     * runs in the form's own [scope], so a caller that goes away does not stop it.
     */
    suspend fun takeNow(scope: CoroutineScope, take: suspend (ChangeRequest<PostFormSlot>) -> Boolean): Boolean {
        val request = ask()
        var taken = false
        start(scope, request) { taken = take(request) }?.join()
        return taken
    }

    /**
     * Runs [block] only while [request] is the newest of its piece, on the main thread, with no suspension between the
     * check and the change, and moves [version]. False, and nothing done, when a newer request was asked.
     */
    fun commitNow(request: ChangeRequest<PostFormSlot>, block: () -> Unit): Boolean {
        if (!isLatest(request)) return false
        block()
        version++
        postFormCommits[request.key] = (postFormCommits[request.key] ?: 0L) + 1
        return true
    }

    /** What the person sees now, to confirm a send by. */
    fun confirmation(): PostFormConfirmation = PostFormConfirmation(version)

    /** Whether the form is still as it was when [confirmation] was taken, with no change under way. */
    fun isAsConfirmed(confirmation: PostFormConfirmation): Boolean = !isWorking && confirmation.version == version
}

/** The work of the post form [form] (one per draft), for as long as the form is on screen. */
@Composable
fun rememberPostFormWork(form: String): PostFormWork = remember(form) { PostFormWork(form) }

/** What a send that was confirmed before the form changed tells. */
const val POST_FORM_CHANGED_SINCE_CONFIRMATION = "確認の後で添付や本文が変わりました。もう一度確認してください"

/** Told when a chosen file comes back to a form that was made again after Android ended the app behind the picker. */
const val POST_FORM_PICK_LOST = "選んでいる間にアプリが終了したため、ファイルを受け取れませんでした。もう一度選んでください"

/** What a send pressed while a picture is still being prepared tells. */
const val POST_FORM_STILL_WORKING = "添付の準備中です。終わってから送信してください"
