package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.media.edit.EditSessionFiles
import com.valoser.futacha.shared.ui.picker.PostFormPiece
import com.valoser.futacha.shared.ui.picker.PostFormSlot
import com.valoser.futacha.shared.ui.picker.postFormCommits
import com.valoser.futacha.shared.util.BoundedSavedNullableText
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.util.fnv1a64OfUtf16Units
import com.valoser.futacha.shared.util.hex16
import com.valoser.futacha.shared.util.isVideoAttachmentName
import kotlinx.coroutines.delay

internal const val KEPT_ATTACHMENTS_DIRECTORY = "private/kept_attachments"

/** How long a kept attachment no screen names again stays (its screen's saved state went with the app's task). */
internal const val KEPT_ATTACHMENT_DAYS = 7

/**
 * Keeps a post form's attachment in a private folder (EditSessionFiles, one folder per [screenKey]) so it comes back
 * when the process ended, or when the screen left the composition and returned: an attachment's bytes never go into saved
 * state, and kept in plain remember it was lost both ways while the form's text came back.
 *
 * Each new [attachment] begins a session: its id is named in the saved state and the one before is let go of first, so a
 * restore finds the picture on the form or none, never the one it replaced (it went out in the other's place). One that
 * could not be written names none and is told by [onNotKept]. A cleared one (sent, removed) ends its session. At its start the screen brings back the session its saved state names, through the location check again
 * ([SanitizedAttachment.locationOnly], [SanitizedAttachment.video]): the kept bytes are the checked ones, so it changes
 * nothing, and the type's promise holds for what is restored. [onRestored] is told it only when no attachment is set and
 * the person did not change the form's attachment ([formKey]) since the read began: a cleared form is empty too.
 *
 * Only a session that holds nothing is let go of. One that could not be read (or checked) this time is the person's
 * picture still: it is tried again a few times, then kept for the next time the screen opens and told by [onNotRead];
 * a picture chosen meanwhile takes its place. While it is on its way back [onComingBack] says so, and a send waits.
 */
@Composable
internal fun KeptAttachment(
    fileSystem: FileSystem?,
    screenKey: String,
    /** The form the attachment is on, as its own [com.valoser.futacha.shared.ui.picker.PostFormWork] is named. */
    formKey: String,
    attachment: SanitizedAttachment?,
    onRestored: (SanitizedAttachment) -> Unit,
    onComingBack: (Boolean) -> Unit,
    onNotRead: () -> Unit,
    /** The attachment is on the form but could not be kept: it would be lost with the process. */
    onNotKept: () -> Unit,
) {
    val slot = PostFormSlot(formKey, PostFormPiece.ATTACHMENT)
    val changes = postFormCommits[slot] ?: 0L
    val sessions = remember(fileSystem, screenKey) {
        fileSystem?.let { EditSessionFiles(it, "$KEPT_ATTACHMENTS_DIRECTORY/${fnv1a64OfUtf16Units(screenKey).hex16()}") }
    }
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var sessionId by rememberSaveable(screenKey, stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    var restoring by remember(sessions) { mutableStateOf(true) }
    // The attachment the session holds now (restored or written): it is not written again as a new one.
    var kept by remember(sessions) { mutableStateOf<SanitizedAttachment?>(null) }
    // The session holds a picture the form does not show: an empty form is then not the person taking it off.
    var notRead by remember(sessions) { mutableStateOf(false) }
    val latestAttachment by rememberUpdatedState(attachment)
    val latestOnRestored by rememberUpdatedState(onRestored)
    val latestOnComingBack by rememberUpdatedState(onComingBack)
    val latestOnNotRead by rememberUpdatedState(onNotRead)
    val latestOnNotKept by rememberUpdatedState(onNotKept)
    // The person's changes counted when the picture was found unreadable: a change after it takes the picture's place.
    var changesAtNotRead by remember(sessions) { mutableLongStateOf(0L) }
    @Suppress("ScreenLoopWhileStopped") // three tries, then it ends
    LaunchedEffect(sessions) {
        val files = sessions ?: run { restoring = false; return@LaunchedEffect }
        val id = sessionId
        val changesBefore = postFormCommits[slot] ?: 0L
        if (id != null && latestAttachment == null) {
            latestOnComingBack(true)
            try {
                var answer = readKeptAttachment(files, id)
                var tries = 1
                while (answer is KeptAttachmentRead.NotRead && tries < KEPT_ATTACHMENT_READS) {
                    delay(KEPT_ATTACHMENT_RETRY_MILLIS * tries++)
                    answer = readKeptAttachment(files, id)
                }
                when (answer) {
                    is KeptAttachmentRead.Whole ->
                        if (latestAttachment == null && (postFormCommits[slot] ?: 0L) == changesBefore) { kept = answer.attachment; latestOnRestored(answer.attachment) }
                    KeptAttachmentRead.Nothing -> sessionId = null
                    is KeptAttachmentRead.NotRead -> {
                        Logger.e("KeptAttachment", "A kept attachment could not be read; it stays kept", answer.cause)
                        changesAtNotRead = changesBefore
                        notRead = true
                        latestOnNotRead()
                    }
                }
            } finally {
                latestOnComingBack(false)
            }
        }
        files.removeAllBut(sessionId).onFailure { failure -> Logger.e("KeptAttachment", "Old kept attachments stay", failure) }
        restoring = false
    }
    LaunchedEffect(sessions, attachment, restoring, if (notRead) changes else 0L) {
        if (restoring) return@LaunchedEffect
        val files = sessions ?: return@LaunchedEffect
        val before = sessionId
        if (attachment != null && attachment === kept) return@LaunchedEffect
        if (attachment == null) {
            if (before != null && (!notRead || changes != changesAtNotRead)) {
                sessionId = null
                kept = null
                // Not cut short by this effect's own restart: [notRead] is one of its keys.
                val ended = lastingWork.async { files.end(before) }
                notRead = false
                ended.await().onFailure { failure -> Logger.e("KeptAttachment", "A kept attachment stays until the next look", failure) }
            }
            return@LaunchedEffect
        }
        val id = EditSessionFiles.newId()
        // Named before it is written, and the one before gone with its name: whatever happens from here (a failure, a
        // process that ends), what is restored is this picture or none.
        sessionId = id
        kept = null
        notRead = false
        // On work that outlives the screen, the removal before it too (a screen that went between the two had named a picture
        // that was then never written): one made again at once reads after it on the files' queue and finds the picture
        // whole. A newer picture ends it by its id.
        lastingWork.async {
            if (before != null) files.end(before).onFailure { failure -> Logger.e("KeptAttachment", "An older kept attachment stays", failure) }
            files.begin(attachment.image, id)
        }.await()
            .onSuccess { kept = attachment }
            .onFailure { failure ->
                Logger.e("KeptAttachment", "The attachment could not be kept", failure)
                sessionId = null
                latestOnNotKept()
            }
    }
}

private const val KEPT_ATTACHMENT_READS = 3
private const val KEPT_ATTACHMENT_RETRY_MILLIS = 300L

/** Told when the kept picture could not be brought back this time. */
internal const val KEPT_ATTACHMENT_NOT_READ_NOTICE = "添付していたファイルを今は読み込めませんでした。画面を開き直すと、もう一度読み込みます"

/** Told when the picture on the form could not be kept: the form goes on, without the safety net. */
internal const val KEPT_ATTACHMENT_NOT_KEPT_NOTICE = "添付ファイルの控えを保存できませんでした。送信前にアプリが終了すると、選び直しが必要です"

internal sealed interface KeptAttachmentRead {
    data class Whole(val attachment: SanitizedAttachment) : KeptAttachmentRead
    data object Nothing : KeptAttachmentRead
    data class NotRead(val cause: Throwable) : KeptAttachmentRead
}

internal suspend fun readKeptAttachment(files: EditSessionFiles, id: String): KeptAttachmentRead =
    files.read(id).fold(
        onSuccess = { found ->
            val image = found?.source ?: return KeptAttachmentRead.Nothing
            val checked = if (image.fileName.isVideoAttachmentName()) SanitizedAttachment.video(image) else SanitizedAttachment.locationOnly(image)
            checked.fold(onSuccess = { KeptAttachmentRead.Whole(it) }, onFailure = { KeptAttachmentRead.NotRead(it) })
        },
        onFailure = { KeptAttachmentRead.NotRead(it) }
    )
