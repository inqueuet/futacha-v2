@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.runtime.mutableStateMapOf
import com.valoser.futacha.shared.util.SanitizedAttachment

/**
 * What a write of a stored value that the caller waits for came to. [Failed]: the store threw; the value may or may not
 * have reached the disk, so it is never taken as kept.
 */
internal enum class FtutterStoredWrite { Written, Unchanged, Refused, Failed }

/**
 * What saving the post sheet's draft came to. Only [Saved] lets the sheet say the text is kept and close: a refused save
 * (the drafts are full) or one that failed leaves the text in the sheet, where the person can still take it.
 */
internal enum class FtutterDraftSave {
    Saved, Refused, Failed,
    /** A clear after a send found a draft written since (newer than the post): it stays, and nothing was written. */
    Newer,
}

/** Saves the sheet's draft and answers how it went (the answer must be read: the file is checked for unread results). */
internal fun interface FtutterDraftSaver {
    suspend fun save(draft: FtutterDraft, announce: Boolean): FtutterDraftSave

    /**
     * Clears the draft once its post went with [sent], while the stored draft holds [sent] or is the one that was stored
     * as the send began (its text could not be kept, and the older one would come back): one written since (typed during
     * the send, or in the sheet opened again after it was left) is newer and stays. Before, the clear wrote an empty draft
     * over whatever was stored. The app's saver does it in one write with the read
     * (`FtutterPostSheetDraftArchitectureTest`); this default, for the tests' savers, never clears.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearSent(sent: FtutterDraft): FtutterDraftSave = FtutterDraftSave.Newer

    /**
     * What the store held for the sheet's draft when it opened (null: not known). Shown and unchanged, it is not written
     * again: the first autosave wrote the sheet's copy back over a draft stored since.
     */
    val storedAtOpen: FtutterDraft? get() = null
}

/**
 * The draft kept while typing. What counts as kept moves only once a save went through: a refused or failed one is tried
 * again on the next change, also when the text comes back to what it was (it was marked kept before the write, so a
 * refused draft was never tried again, and typing back to it skipped it as unchanged).
 */
internal class FtutterDraftAutosave(initial: FtutterDraft?, private val saver: FtutterDraftSaver) {
    /** What was kept last; null: nothing known kept yet, so the first draft is saved whatever it is. */
    private var kept: FtutterDraft? = initial

    fun isKept(current: FtutterDraft): Boolean = current == kept

    suspend fun keep(current: FtutterDraft) {
        if (current == kept) return
        if (saver.save(current, false) == FtutterDraftSave.Saved) kept = current
    }
}

/** How a draft save is told from the write of the stored drafts, and whether the drafts refused it. */
internal fun ftutterDraftSaveOf(write: FtutterStoredWrite, refusedByTheDrafts: Boolean): FtutterDraftSave = when (write) {
    FtutterStoredWrite.Written, FtutterStoredWrite.Unchanged ->
        if (refusedByTheDrafts) FtutterDraftSave.Refused else FtutterDraftSave.Saved
    FtutterStoredWrite.Refused -> FtutterDraftSave.Refused
    FtutterStoredWrite.Failed -> FtutterDraftSave.Failed
}

/** A post that failed to send: the text it was sent with and its picture, which go back together. */
internal data class FtutterFailedPost(val draft: FtutterDraft, val image: SanitizedAttachment?)

/** The most picture bytes the failed posts hold together, and the most failed posts with a picture. */
internal const val FTUTTER_FAILED_POST_PICTURES_MAX_BYTES = 64L * 1024 * 1024
internal const val FTUTTER_FAILED_POST_PICTURES_MAX_COUNT = 8

/** What a failure tells when it took the pictures of older failed posts off to stay within the limits. */
internal fun ftutterFailedPicturesDroppedNotice(count: Int): String =
    "前に送れなかった書き込み${count}件の画像を外しました（本文は残っています）"

/**
 * The posts that failed to send, one per draft (the reply to a thread, a new thread on a board). A single slot held the
 * last failure only: another post's sheet opened and closed, sent or failed, took away or replaced the picture of the
 * first; and the picture came back with whatever text the drafts then held, which a refused save had left older.
 * Each failure now keeps its own text with its picture, until that same draft is sent or its sheet is closed.
 *
 * - A draft of the same post kept since ([textKept]) is newer than the failed text and replaces it: the failed text
 *   came back over it while the record lived on (the sheet taken away without being closed).
 * - The pictures are held in memory, so they have limits together ([FTUTTER_FAILED_POST_PICTURES_MAX_BYTES], at most
 *   [FTUTTER_FAILED_POST_PICTURES_MAX_COUNT] posts): a failure past them takes the pictures of the oldest failed posts
 *   off, keeps their text, and answers how many it took off, to be told. The newest failure always keeps its own.
 */
internal class FtutterFailedPosts(
    private val maxPictureBytes: Long = FTUTTER_FAILED_POST_PICTURES_MAX_BYTES,
    private val maxPictures: Int = FTUTTER_FAILED_POST_PICTURES_MAX_COUNT,
) {
    private val posts = mutableStateMapOf<String, FtutterFailedPost>()
    /** The drafts with a failed post, oldest failure first. */
    private val order = ArrayList<String>()

    /** What the sheet of [draftKey] opens with: the failed post's text and picture, or null. */
    fun of(draftKey: String): FtutterFailedPost? = posts[draftKey]

    /** Keeps [post] for [draftKey]; answers how many older failed posts had their picture taken off. */
    fun failed(draftKey: String, post: FtutterFailedPost): Int {
        posts[draftKey] = post
        val _ = order.remove(draftKey)
        order += draftKey
        var dropped = 0
        fun withPictures() = order.filter { posts[it]?.image != null }
        fun bytes() = withPictures().sumOf { posts[it]?.image?.bytes?.size?.toLong() ?: 0L }
        while (true) {
            val held = withPictures()
            if (held.size <= maxPictures && bytes() <= maxPictureBytes) break
            val oldest = held.firstOrNull { it != draftKey } ?: break
            posts[oldest] = posts.getValue(oldest).copy(image = null)
            dropped++
        }
        return dropped
    }

    /** A draft of [draftKey] was kept: it is the text the sheet comes back with, not the failed one. */
    fun textKept(draftKey: String, draft: FtutterDraft) {
        val post = posts[draftKey] ?: return
        posts[draftKey] = post.copy(draft = draft)
    }

    /** The sheet of [draftKey] was sent or closed: only its own failure goes. */
    fun ended(draftKey: String) {
        val _ = posts.remove(draftKey)
        val _ = order.remove(draftKey)
    }
}

/**
 * This mode's failed posts, as long as the app: held by the screen, a post that failed after the mode or the activity went
 * lost its picture (the draft holds only the text).
 */
internal val ftutterFailedPosts = FtutterFailedPosts()

/**
 * Whether [draftKey]'s stored draft is still [sent], or the one stored as its send began ([storedAtSend], null: the send
 * is not known): only then does the clear after the send take it.
 */
internal fun ftutterDraftStillSent(items: Map<String, FtutterDraft>, draftKey: String, sent: FtutterDraft, storedAtSend: FtutterDraft?): Boolean =
    (items[draftKey] ?: FtutterDraft()).let { it == sent || it == storedAtSend }
