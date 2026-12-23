package com.valoser.futacha.shared.ui.picker

/**
 * The text a post was sent with and when the send began, for the clear of its draft once it went. The clear takes the
 * stored draft while it holds this text, or was written before the send began (the autosave behind the last letters:
 * older than the post, it would come back as a draft of it). A draft written since with other text (typed during the
 * send, or in the post's screen opened again after it was left) is newer than the post and stays. Before, every mode's
 * clear took whatever the draft held by then.
 */
internal data class SentText(val subject: String, val comment: String, val sentAtMillis: Long) {
    /** Whether a stored draft of [subject] and [comment], written at [updatedAtMillis], is this text or an older one. */
    fun covers(subject: String, comment: String, updatedAtMillis: Long): Boolean =
        updatedAtMillis <= sentAtMillis || subject == this.subject && comment == this.comment
}
