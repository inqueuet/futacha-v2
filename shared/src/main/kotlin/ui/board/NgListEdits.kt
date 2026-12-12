package com.valoser.futacha.shared.ui.board

/**
 * A string-list persistence callback that can also re-apply an edit to the
 * latest stored list atomically.  Invoked as a plain function it replaces the
 * whole list (kept for callers that build their own list).
 */
internal class AtomicStringListPersister(
    private val replace: (List<String>) -> Unit,
    private val atomicEdit: (((List<String>) -> List<String>) -> Unit)?
) : (List<String>) -> Unit {
    override fun invoke(updated: List<String>) = replace(updated)

    fun persistEdit(updated: List<String>, edit: (List<String>) -> List<String>) {
        val apply = atomicEdit
        if (apply != null) apply(edit) else replace(updated)
    }
}

/**
 * Persists an add/remove edit.  With an [AtomicStringListPersister] the edit is
 * re-applied to the latest stored list, so quick consecutive edits computed
 * from the same UI snapshot no longer overwrite each other.
 */
internal fun ((List<String>) -> Unit).persistListEdit(
    updated: List<String>,
    edit: (List<String>) -> List<String>
) {
    if (this is AtomicStringListPersister) persistEdit(updated, edit) else invoke(updated)
}
