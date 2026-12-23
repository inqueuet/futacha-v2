@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

/**
 * Every command of the posting form, by every way in: the toolbar's buttons and long presses, the "その他" menu, the top
 * bar's paste and a picker's paste. One gate: a command runs only while no work of the form is under way ([busy]: a
 * send, an attachment being prepared or kept, an upload, a paste, Help being opened), checked as it is invoked, and
 * [enabled] is the same check, so a button shown usable and the command it runs never disagree. Before, the toolbar's
 * buttons checked the work but the menu only checked that the command existed: a reset or a discard moved to the menu
 * ran while an attachment was being kept, and that save then put the attachment back.
 */
internal class ToshiakiPostCommands(private val busy: () -> Boolean, private val commands: Map<String, () -> Unit>) {
    /** No work of the form is under way: what [enabled] and [run] check. */
    val idle: Boolean get() = !busy()

    fun has(key: String): Boolean = key in commands

    fun enabled(key: String): Boolean = has(key) && idle

    fun run(key: String) {
        if (enabled(key)) commands.getValue(key)()
    }
}

/**
 * The rounds of one posting form: a reset, a discard and a send start the form over, and an answer asked for in an
 * earlier round (the network info) is not written into it. Before, a slow network info answered after a reset and its
 * host name and address went into the form that had been cleared, or into the text being confirmed for sending.
 * Main thread only.
 */
internal class ToshiakiPostRounds {
    private var round = 0

    fun startOver() {
        round++
    }

    /** Asks [ask] and hands its answer to [use] only while the form was not started over meanwhile. */
    suspend fun <T> answerFor(ask: suspend () -> T, use: (T) -> Unit) {
        val asked = round
        val answer = ask()
        if (round == asked) use(answer)
    }
}

/**
 * The attachment files a posting form no longer uses, and when they go: only once a draft that does not name them was
 * saved (or the draft was deleted), and while no save naming them is still under way. Removed at once, as before, a
 * stop between the change and the next draft save left the saved draft naming a file that was gone. A kill before the
 * removal leaves a file no draft names: kept, not lost. Main thread only.
 */
internal class ToshiakiRetiredAttachments(private val remove: suspend (String) -> Unit) {
    private val retired = mutableSetOf<String>()
    private val naming = mutableMapOf<String, Int>()

    /** [locator] is not the form's attachment any more. */
    fun retire(locator: String?) {
        if (locator != null) retired += locator
    }

    /** [locator] is the form's attachment (again): it stays. */
    fun named(locator: String) {
        retired -= locator
    }

    /**
     * Saves a draft that names [named] through [save] (false: nothing was saved), then removes the retired files that
     * this draft and the form ([current]) do not name. A failed save removes nothing and goes on to the caller.
     */
    suspend fun saveDraft(named: String?, current: () -> String?, save: suspend () -> Boolean) {
        val before = retired.toList()
        named?.let { naming[it] = (naming[it] ?: 0) + 1 }
        val saved = try {
            save()
        } finally {
            named?.let { locator ->
                val left = (naming[locator] ?: 1) - 1
                if (left > 0) naming[locator] = left else naming -= locator
            }
        }
        if (saved) removeUnnamed(before, named, current)
    }

    /** The form's draft was deleted: the retired files the form ([current]) does not name go. */
    suspend fun draftDeleted(current: () -> String?) = removeUnnamed(retired.toList(), null, current)

    private suspend fun removeUnnamed(candidates: List<String>, savedWith: String?, current: () -> String?) {
        for (locator in candidates) {
            if (locator == savedWith || locator == current() || (naming[locator] ?: 0) > 0) continue
            if (!retired.remove(locator)) continue
            remove(locator)
        }
    }
}

/** The send refused while the draft's picture is named but not read: sending would drop it and then delete it. */
internal const val TOSHIAKI_DRAFT_ATTACHMENT_NOT_HELD_REFUSAL = "下書きの添付ファイルを読み込めていないので送りません。画面を開き直すか、添付を選び直すか外してください"

/** Told when a draft's picture cannot be read as the form opens: the draft keeps it, and a picture chosen replaces it. */
internal const val TOSHIAKI_DRAFT_ATTACHMENT_UNREAD_NOTICE = "下書きの添付ファイルを読み込めませんでした。下書きには残してあります（選び直すと置き換わります）"

/**
 * The draft saved by a form that could not read its stored draft as it opened, once it can be read: each field the
 * person [edited] is the form's, every other one stays as [stored] holds it (none stored: the form as it is). A body
 * typed before the stored one was read goes after it, as text typed during a read; the form then takes this draft as
 * its own, so it is joined once.
 */
internal fun toshiakiDraftOverUnreadStored(
    stored: com.valoser.futacha.shared.classic.ClassicReplyDraft?,
    form: com.valoser.futacha.shared.classic.ClassicReplyDraft,
    edited: Set<ToshiakiPostDraftField>,
): com.valoser.futacha.shared.classic.ClassicReplyDraft {
    if (stored == null) return form
    fun <T> pick(field: ToshiakiPostDraftField, formValue: T, storedValue: T): T = if (field in edited) formValue else storedValue
    val pictureEdited = ToshiakiPostDraftField.ATTACHMENT in edited
    return stored.copy(
        tabKey = form.tabKey,
        name = pick(ToshiakiPostDraftField.NAME, form.name, stored.name),
        email = pick(ToshiakiPostDraftField.EMAIL, form.email, stored.email),
        subject = pick(ToshiakiPostDraftField.SUBJECT, form.subject, stored.subject),
        comment = if (ToshiakiPostDraftField.COMMENT in edited) joinTypedAfterStored(stored.comment, form.comment) else stored.comment,
        deleteKey = pick(ToshiakiPostDraftField.DELETE_KEY, form.deleteKey, stored.deleteKey),
        attachmentUri = if (pictureEdited) form.attachmentUri else stored.attachmentUri,
        attachmentIsHandwriting = if (pictureEdited) form.attachmentIsHandwriting else stored.attachmentIsHandwriting,
        updatedAtEpochMillis = form.updatedAtEpochMillis
    )
}

internal fun joinTypedAfterStored(stored: String, typed: String): String = when {
    stored.isBlank() -> typed
    typed.isBlank() || typed == stored || typed.startsWith(stored) -> if (typed.isBlank()) stored else typed
    else -> stored.trimEnd('\n') + "\n" + typed
}

/** Whether a draft holds anything to keep. */
internal fun com.valoser.futacha.shared.classic.ClassicReplyDraft.holdsAnything(): Boolean =
    name.isNotEmpty() || email.isNotEmpty() || subject.isNotEmpty() || comment.isNotEmpty() || deleteKey.isNotEmpty() ||
        attachmentUri != null

internal fun com.valoser.futacha.shared.classic.ClassicReplyDraft.asBuildDraft(boardKey: String) =
    com.valoser.futacha.shared.classic.ClassicBuildDraft(
        boardKey = boardKey, name = name, email = email, subject = subject, comment = comment, attachmentUri = attachmentUri,
        attachmentIsHandwriting = attachmentIsHandwriting, deleteKey = deleteKey, updatedAtEpochMillis = updatedAtEpochMillis
    )

internal fun com.valoser.futacha.shared.classic.ClassicBuildDraft.asReplyDraft(ownerKey: String) =
    com.valoser.futacha.shared.classic.ClassicReplyDraft(
        tabKey = ownerKey, name = name, email = email, subject = subject, comment = comment, attachmentUri = attachmentUri,
        attachmentIsHandwriting = attachmentIsHandwriting, deleteKey = deleteKey, updatedAtEpochMillis = updatedAtEpochMillis
    )
