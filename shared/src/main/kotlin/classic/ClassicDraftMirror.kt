package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.stableCompatHash

/*
 * A mode that keeps drafts of its own (ふたばー風) copies them into the shared reply drafts, so the other modes' write
 * screens show them. The copy used to decide from the text alone: a row with the same subject and body was taken
 * as its own, a write replaced every field (the name, the mail, the picture and the delete key the other mode had there
 * went), a removal took whatever row had the key, and a row another mode had sent and removed was written again from the
 * old local draft. The record of what was written lived in the screen and was lost with it.
 *
 * Now the store keeps, per mode and tab, a record of the row the mode last wrote (a fingerprint of every field) and the
 * time of the local draft it came from, and decides each change in the same transaction as the write
 * ([classicDraftMirrorStep]). A row is the mode's own only while it is exactly what the mode wrote (or what it took over,
 * [DraftMirrorClaim]); only then are its subject and body changed (the other fields stay) or the row removed. A row
 * another mode changed or removed is left alone; after another mode removed it, it is written again only once the local
 * draft changes.
 */

/** One mode's own draft for a shared tab: the text it shows the other modes and the time it was last changed. */
data class ModeDraftText(val subject: String, val comment: String, val updatedAtEpochMillis: Long)

/** The store's record of the row a mode wrote: its fingerprint ([GONE] once another mode removed it) and the local time. */
data class DraftMirrorRecord(val rowFingerprint: String, val localUpdatedAtEpochMillis: Long) {
    fun encode(): String = "$rowFingerprint|$localUpdatedAtEpochMillis"

    companion object {
        /** The row the mode wrote was removed by another mode (sent or thrown away): not written again for the same local draft. */
        const val GONE = "gone"

        fun decode(value: String?): DraftMirrorRecord? {
            val fingerprint = value?.substringBefore('|', "")?.takeIf { it.isNotEmpty() } ?: return null
            val time = value.substringAfter('|', "").toLongOrNull() ?: return null
            return DraftMirrorRecord(fingerprint, time)
        }
    }
}

/** Every field of the row, so a change by another mode to any of them (the picture too) makes the row not the mode's own. */
fun ClassicReplyDraft.mirrorFingerprint(): String = stableCompatHash(
    listOf(tabKey, name, email, subject, comment, attachmentUri.orEmpty(), attachmentIsHandwriting.toString(), deleteKey, updatedAtEpochMillis.toString())
        .joinToString("\u0000") { "${it.length}:$it" }
)

/** What one tab's mirror change does: the row to write or remove, and the record to keep (null: none). */
sealed interface DraftMirrorStep {
    val record: DraftMirrorRecord?

    /** Write [row] (a new one, or the mode's own with its subject and body changed). */
    data class Write(val row: ClassicReplyDraft, override val record: DraftMirrorRecord) : DraftMirrorStep

    /** Remove the row: it is the mode's own and the mode's draft is gone (sent or thrown away). */
    data object Remove : DraftMirrorStep { override val record: DraftMirrorRecord? = null }

    /**
     * Take the mode's subject and body off its own row and leave [row] to the other modes: it holds a picture the mode took
     * over with the row and never showed. Before, sending or throwing away the text removed the picture with it.
     */
    data class Release(val row: ClassicReplyDraft) : DraftMirrorStep { override val record: DraftMirrorRecord? = null }

    /** Touch no row; keep [record] (null removes it). */
    data class Keep(override val record: DraftMirrorRecord?) : DraftMirrorStep
}

/**
 * The step for one tab. [current] is the shared row now, [record] what the mode wrote last, [local] the mode's own draft
 * (null: it has none, it was sent or thrown away), [tabExists] whether the shared tab is there (a draft hangs on its tab).
 */
fun classicDraftMirrorStep(
    tabKey: String,
    current: ClassicReplyDraft?,
    record: DraftMirrorRecord?,
    local: ModeDraftText?,
    tabExists: Boolean
): DraftMirrorStep {
    if (!tabExists) return DraftMirrorStep.Keep(null)
    val own = record != null && current != null && current.mirrorFingerprint() == record.rowFingerprint
    if (local == null || local.subject.isBlank() && local.comment.isBlank()) {
        return when {
            !own -> DraftMirrorStep.Keep(null)
            // The mode never writes a picture into a shared row, so one that is there is another mode's.
            current!!.attachmentUri != null -> DraftMirrorStep.Release(current.copy(subject = "", comment = ""))
            else -> DraftMirrorStep.Remove
        }
    }
    fun write(row: ClassicReplyDraft) = DraftMirrorStep.Write(row, DraftMirrorRecord(row.mirrorFingerprint(), local.updatedAtEpochMillis))
    val fresh = ClassicReplyDraft(tabKey = tabKey, subject = local.subject, comment = local.comment, updatedAtEpochMillis = local.updatedAtEpochMillis)
    return when {
        own -> when {
            local.updatedAtEpochMillis == record!!.localUpdatedAtEpochMillis -> DraftMirrorStep.Keep(record)
            current!!.subject == local.subject && current.comment == local.comment ->
                DraftMirrorStep.Keep(record.copy(localUpdatedAtEpochMillis = local.updatedAtEpochMillis))
            // Only the subject and the body are the mode's; the name, the mail, the picture and the delete key stay.
            else -> write(current.copy(subject = local.subject, comment = local.comment, updatedAtEpochMillis = local.updatedAtEpochMillis))
        }
        record == null -> if (current == null) write(fresh) else DraftMirrorStep.Keep(null)
        current == null -> when {
            // Removed by another mode: written again only for a local draft changed since.
            local.updatedAtEpochMillis > record.localUpdatedAtEpochMillis -> write(fresh)
            else -> DraftMirrorStep.Keep(DraftMirrorRecord(DraftMirrorRecord.GONE, record.localUpdatedAtEpochMillis))
        }
        // Another mode changed the row: it is theirs now.
        else -> DraftMirrorStep.Keep(null)
    }
}

/** A row the mode took over (it opened its writing with another mode's draft): the mode's own while it stays [seen]. */
data class DraftMirrorClaim(val tabKey: String, val seen: ClassicReplyDraft)
