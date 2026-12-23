package com.valoser.futacha.shared.state

/**
 * What an edit of a stored word list (NG words, NG headers, catalog NG words, watch words) did. The edits answered
 * nothing, and the screens said 「追加しました」 before the write, which could be refused (the stored list unreadable) or
 * fail; the failure was only logged. A screen tells the person only after this answer.
 */
enum class WordListEdit {
    /** Written. */
    SAVED,

    /** The stored list could not be read: nothing was written over it. */
    UNREADABLE,

    /** The write failed: the stored list is as it was. */
    NOT_SAVED;

    /** What to tell the person: [done] when saved, else why not. */
    fun message(done: String): String = when (this) {
        SAVED -> done
        UNREADABLE -> "保存されている一覧を読めないため、変更できませんでした"
        NOT_SAVED -> "保存できませんでした"
    }

    /**
     * Throws when not saved, for a caller whose failure handling already tells the person (a mode's store launcher):
     * the refusal reaches that notice instead of being taken for done.
     */
    fun orThrow() {
        if (this != SAVED) throw WordListEditRefused(this)
    }

    companion object {
        fun of(written: Boolean): WordListEdit = if (written) SAVED else NOT_SAVED
    }
}

/** A word-list edit that was not saved ([WordListEdit.orThrow]). */
class WordListEditRefused(val edit: WordListEdit) : IllegalStateException(edit.message(""))
