package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.StateRef

/**
 * Whether a left-edge swipe may open the board list. It may not while anything else is on top of the thread: the swipe
 * would open the list under a writing screen or a sheet, and the next Back would then close the wrong thing.
 */
internal fun futaberDrawerGestureAllowed(
    drawerOpen: Boolean,
    managePanelOpen: Boolean,
    settingsOpen: Boolean,
    writing: Boolean,
    tabSheetOpen: Boolean,
    dialogOpen: Boolean
): Boolean = !(drawerOpen || managePanelOpen || settingsOpen || writing || tabSheetOpen || dialogOpen)

/** What Back does on a thread screen: close the board list when it is open (it is on top), else leave the thread. */
internal enum class FutaberThreadBack { CloseDrawer, LeaveThread }

internal fun futaberThreadBack(drawerOpen: Boolean): FutaberThreadBack =
    if (drawerOpen) FutaberThreadBack.CloseDrawer else FutaberThreadBack.LeaveThread

/** The subject and the text a write screen opens with. */
internal data class FutaberPostStart(val subject: String, val comment: String)

/**
 * What the write screen starts from: the text still in the screen when the same target is already being written (a
 * quote-mode round trip keeps the target, and the 400 ms that saves the draft may not have run yet), else the saved draft.
 */
internal fun futaberPostStart(
    draft: FutaberDraft?,
    target: FutaberPostTarget,
    currentTarget: FutaberPostTarget?,
    currentSubject: String,
    currentComment: String
): FutaberPostStart =
    if (currentTarget != null && currentTarget.draftKey == target.draftKey) FutaberPostStart(currentSubject, currentComment)
    else FutaberPostStart(draft?.subject.orEmpty(), draft?.comment.orEmpty())

/** Told when the write screen was to be left but its draft could not be kept: it stays open with the text. */
internal const val FUTABER_WRITE_SCREEN_KEPT_NOTICE = "下書きを残せなかったので、書き込み画面を閉じませんでした"
internal const val FUTABER_AI_MOVE_OVERTAKEN_NOTICE = "書き込み画面が先に変わったため、AI操作の移動をしませんでした"

/** Told when an AI draft came with a subject while one was already typed: the typed one stays. */
internal const val FUTABER_AI_SUBJECT_KEPT_NOTICE = "件名は入力済みのため変えませんでした"

/** How long a notice stays before it goes away by itself. */
internal const val FUTABER_NOTICE_MILLIS = 4_000L

/** Told when the screen was rebuilt while a file was attached: the file's bytes are not kept across that. */
internal const val FUTABER_ATTACHMENT_LOST_NOTICE = "画面が作り直されたため、添付したファイルが外れました。もう一度選んでください"

/** Told when a post went out but this device could not note it (the post itself is not undone). */
internal const val FUTABER_POST_NOTE_FAILED_NOTICE = "書き込みは送信されましたが、端末に記録できませんでした"

/** Whether the "file got lost" notice is due: the flag said a file was attached, and a post is being written without one. */
internal fun futaberAttachmentLostNoticeDue(wasAttached: Boolean, writing: Boolean, hasAttachment: Boolean): Boolean =
    wasAttached && writing && !hasAttachment

/** Told when a history row was deleted but its auto-saved copy of the thread could not be removed. */
internal const val FUTABER_AUTO_SAVE_DELETE_FAILED_NOTICE = "履歴は削除しましたが、自動保存した本文を削除できませんでした"

/**
 * Leaves the write screen, then runs [then]: only once its text is in the drafts (written, or there already), saved
 * again while more was typed meanwhile. A draft that could not be kept leaves the screen open with its text, says so,
 * and [then] does not run. Every way out goes through here (閉じる, another board, a thread or catalog opened over it from
 * a link or an AI command, another post's screen). Before, each saved without waiting and closed whatever the answer,
 * and a thread or catalog opened behind the write screen.
 *
 * [saveText] answers once, through one of its two callbacks; [afterTurn] runs a step after the store's turn has ended
 * (the answer comes inside it). A screen closed or moved to another post meanwhile is left as that way out made it.
 */
internal fun futaberLeaveWriteScreen(
    postTargetRef: StateRef<FutaberPostTarget?>,
    postSubjectRef: StateRef<String>,
    postCommentRef: StateRef<String>,
    saveText: (target: FutaberPostTarget, subject: String, comment: String, onNotSaved: () -> Unit, onStored: () -> Unit) -> Unit,
    afterTurn: (step: () -> Unit) -> Unit,
    notify: (String) -> Unit,
    answer: (FutaberLeave) -> Unit,
) {
    var postTarget by postTargetRef
    val postSubject by postSubjectRef
    val postComment by postCommentRef
    val target = postTarget ?: return answer(FutaberLeave.Left)
    fun attempt() {
        val subject = postSubject
        val comment = postComment
        saveText(
            target, subject, comment,
            {
                afterTurn {
                    if (postTarget == target) {
                        notify(FUTABER_WRITE_SCREEN_KEPT_NOTICE)
                        answer(FutaberLeave.Kept)
                    } else answer(FutaberLeave.Overtaken)
                }
            },
            {
                afterTurn {
                    if (postTarget != target) answer(FutaberLeave.Overtaken)
                    else if (postSubject != subject || postComment != comment) attempt()
                    else {
                        postTarget = null
                        answer(FutaberLeave.Left)
                    }
                }
            },
        )
    }
    attempt()
}

/** How a leave of the write screen ended: what was asked after it goes on only on [Left]. */
internal enum class FutaberLeave {
    /** The screen is left, its text kept (or there was none). */
    Left,
    /** Its text could not be kept: the screen stays open, and that was told. */
    Kept,
    /** Something else closed the screen or put another post on it meanwhile. */
    Overtaken,
}

/** How a move a command (or a button) asked ended. */
internal enum class FutaberMove {
    Moved,
    /** The write screen over it could not be left: its draft was not kept, and that was told. */
    WriteScreenKept,
    /** The write screen was closed or changed by something else before the move. */
    Overtaken,
    /** The post screen asked was refused (a send in flight); that was told. */
    Refused,
}

internal fun FutaberLeave.asMove(): FutaberMove = when (this) {
    FutaberLeave.Left -> FutaberMove.Moved
    FutaberLeave.Kept -> FutaberMove.WriteScreenKept
    FutaberLeave.Overtaken -> FutaberMove.Overtaken
}

/**
 * One leave of the write screen at a time. A way out asked while a leave waits for its save joins it: it gets the same
 * answer, after the ways asked before it, so each goes on in the order it was asked. Before, the second found the screen
 * already closed by the first and dropped what it was to do (an AI reply draft for another thread opened the thread
 * but never the draft). The screen's callbacks and [futaberLeaveWriteScreen]'s afterTurn run on the main thread only.
 */
internal class FutaberWriteScreenLeaving {
    private var waiting: MutableList<(FutaberLeave) -> Unit>? = null

    fun leave(
        postTargetRef: StateRef<FutaberPostTarget?>,
        postSubjectRef: StateRef<String>,
        postCommentRef: StateRef<String>,
        saveText: (target: FutaberPostTarget, subject: String, comment: String, onNotSaved: () -> Unit, onStored: () -> Unit) -> Unit,
        afterTurn: (step: () -> Unit) -> Unit,
        notify: (String) -> Unit,
        answer: (FutaberLeave) -> Unit,
    ) {
        waiting?.let { joined -> joined += answer; return }
        val joined = mutableListOf(answer)
        waiting = joined
        futaberLeaveWriteScreen(postTargetRef, postSubjectRef, postCommentRef, saveText, afterTurn, notify) { outcome ->
            if (waiting === joined) waiting = null
            joined.toList().forEach { it(outcome) }
        }
    }
}

/**
 * The subject after an AI draft is opened: a subject typed already stays (the caller tells it was kept), otherwise the
 * draft's. Before, the draft's subject replaced what was typed, while its comment was added to the typed one.
 */
internal fun futaberSubjectWithAiDraft(typed: String, offered: String): String =
    if (offered.isEmpty() || (typed.isNotBlank() && typed != offered)) typed else offered
