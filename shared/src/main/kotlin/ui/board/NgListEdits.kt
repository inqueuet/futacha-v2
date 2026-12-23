package com.valoser.futacha.shared.ui.board

/**
 * A string-list persistence callback that can also re-apply an edit to the
 * latest stored list atomically.  Invoked as a plain function it replaces the
 * whole list (kept for callers that build their own list).
 */
internal class AtomicStringListPersister(
    private val replace: (List<String>) -> Unit,
    /** Applies the edit to the stored list and tells what it did (the answer comes after the write). */
    private val atomicEdit: (((List<String>) -> List<String>, (com.valoser.futacha.shared.state.WordListEdit) -> Unit) -> Unit)?
) : (List<String>) -> Unit {
    override fun invoke(updated: List<String>) = replace(updated)

    fun persistEdit(updated: List<String>, edit: (List<String>) -> List<String>, told: (com.valoser.futacha.shared.state.WordListEdit) -> Unit) {
        val apply = atomicEdit
        if (apply != null) apply(edit, told) else { replace(updated); told(com.valoser.futacha.shared.state.WordListEdit.SAVED) }
    }
}

/**
 * Persists an add/remove edit.  With an [AtomicStringListPersister] the edit is
 * re-applied to the latest stored list, so quick consecutive edits computed
 * from the same UI snapshot no longer overwrite each other.
 */
internal fun ((List<String>) -> Unit).persistListEdit(
    updated: List<String>,
    edit: (List<String>) -> List<String>,
    /** Told what the write did, after it: a screen says 「追加しました」 only then. */
    told: (com.valoser.futacha.shared.state.WordListEdit) -> Unit,
) {
    if (this is AtomicStringListPersister) persistEdit(updated, edit, told)
    else { invoke(updated); told(com.valoser.futacha.shared.state.WordListEdit.SAVED) }
}
