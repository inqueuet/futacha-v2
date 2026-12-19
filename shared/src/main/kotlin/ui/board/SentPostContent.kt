package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.ImageData

/**
 * Everything a form showed when its post was sent: every field, the picture it sent and the picture it had not taken yet.
 * After the post went through, the post is cleared only while the form still shows it ([isStillShownBy]: the subject, the
 * body, the picture and the picture not taken yet); a form written on while it was being sent (the futacha forms close on
 * sending and can be opened again) keeps what was written. The name, the mail and the delete key are cleared (where a
 * form clears them) only where they are still what was sent ([stillSent]): one changed while sending keeps its new value.
 * A reply, a new thread and the stored draft ([FutachaSendAttempt]) decide it here, so they cannot differ.
 *
 * No field has a default, so a field added to a form must be passed here. Before, the picture not taken yet was not
 * looked at (it went with the clearing), a picture was the same when its name and size were, and a name, a mail or a
 * delete key changed while sending was cleared with the rest.
 */
internal class SentPostContent(
    private val name: String,
    private val email: String,
    private val subject: String,
    private val comment: String,
    private val password: String,
    private val attachment: ImageData?,
    private val pending: ImageData?,
) {
    /** Whether [current] still shows the post that was sent: its subject, body and pictures (by what they are). */
    fun isStillShownBy(current: SentPostContent): Boolean =
        current.subject == subject && current.comment == comment &&
            samePostPicture(current.attachment, attachment) && samePostPicture(current.pending, pending)

    /** Which of the name, the mail and the delete key in [current] are still what was sent (each may be cleared). */
    fun stillSent(current: SentPostContent): StillSentFields =
        StillSentFields(name = current.name == name, email = current.email == email, password = current.password == password)
}

/** For each of these fields, whether it is still what was sent: only then may a clearing take it. */
internal data class StillSentFields(val name: Boolean, val email: Boolean, val password: Boolean)

/** The same picture: the same bytes, name and handwriting flag (not only the same name and size). */
internal fun samePostPicture(a: ImageData?, b: ImageData?): Boolean =
    if (a == null || b == null) a == null && b == null
    else a.fileName == b.fileName && a.isHandwriting == b.isHandwriting && a.bytes.contentEquals(b.bytes)
