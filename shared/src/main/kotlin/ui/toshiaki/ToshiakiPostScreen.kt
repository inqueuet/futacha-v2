@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberUpdatedState
import com.valoser.futacha.shared.ui.EndsAfter
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.R
import androidx.compose.ui.res.painterResource
import coil3.compose.AsyncImage
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.classicToolbarMenuItems
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.reconcileCompatToolbar
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.network.defaultBoardPostingCapabilities
import com.valoser.futacha.shared.ui.board.rememberAttachmentPickerLauncher
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.time.Clock
import com.valoser.futacha.shared.state.classicstore.deleteCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.restoreCompatDraftAttachment
import com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.util.fieldEdit

internal val toshiakiSecondaryPostNumberRegex = Regex("[0-9]+")
internal val toshiakiSecondarySageTokenRegex = Regex("(^|[${REGEX_SPACE}])sage($|[${REGEX_SPACE}])", RegexOption.IGNORE_CASE)
internal const val TOSHIAKI_POST_NAME_MAX_CHARS = 100
internal const val TOSHIAKI_POST_EMAIL_MAX_CHARS = 100
internal const val TOSHIAKI_POST_SUBJECT_MAX_CHARS = 100
internal const val TOSHIAKI_POST_COMMENT_MAX_CHARS = 10_000

/**
 * Whether the comment (now [currentLength] long) takes [text]: a restored draft always (kept whole, however long), any
 * other text when it fits the limit or is no longer than what is there (so an over-long draft can still be shortened).
 */
internal fun toshiakiCommentTakes(currentLength: Int, text: String, restoringDraft: Boolean): Boolean =
    restoringDraft || text.length <= TOSHIAKI_POST_COMMENT_MAX_CHARS || text.length <= currentLength

/** Why [addition] was not added to the comment: it would pass the limit, and a cut would lose its end unseen. */
internal fun toshiakiCommentFullMessage(addition: String): String =
    "本文が${TOSHIAKI_POST_COMMENT_MAX_CHARS}文字を超えるため「${addition.lineSequence().first().cutText(40)}」を追記できませんでした"

/** An upload went through, but its name would pass the comment's limit: the name is told instead of added. */
internal fun toshiakiUploadedButCommentFullMessage(fileName: String): String =
    "$fileName をあぷ小へ上げましたが、本文が${TOSHIAKI_POST_COMMENT_MAX_CHARS}文字を超えるため足していません"

/**
 * Post failures (above all the 12.4 "result unknown, check the thread before resending" text) are
 * long and decide whether the user re-posts, so they stay until acknowledged instead of fading
 * out like the short notices.
 */
internal fun toshiakiPostFailureMessage(error: Throwable, isBuild: Boolean): String =
    com.valoser.futacha.shared.ui.board.postFailureMessage(error) { refused ->
        refused.message?.takeIf { it.isNotBlank() } ?: if (isBuild) "スレッドを立てられませんでした" else "投稿できませんでした"
    }

@Suppress("UNUSED_PARAMETER")
internal fun applyCompatMailPreset(email: String, preset: String, isBuild: Boolean): String = when (preset) {
    // The reference labels are upper-case, while the values posted to Futaba
    // intentionally use lower-case ASCII command tokens.
    "ID表示" -> "id表示"
    "IP表示" -> "ip表示"
    "sage" -> "sage"
    else -> email
}

internal fun toshiakiPostMailPresets(isBuild: Boolean): List<String> =
    if (isBuild) listOf("ID表示", "IP表示", "sage") else listOf("sage")

internal data class ToshiakiPostResetFields(
    val name: String,
    val email: String,
    val subject: String,
    val comment: String,
    val deleteKey: String
)

internal fun toshiakiPostResetFields(
    isBuild: Boolean,
    currentDeleteKey: String,
    initialDraft: ClassicReplyDraft
): ToshiakiPostResetFields = if (isBuild) {
    // PostBuildActivity clears the editable content but deliberately keeps the
    // current deletion key. PostResponseActivity restores its opening draft.
    ToshiakiPostResetFields("", "", "", "", currentDeleteKey)
} else {
    ToshiakiPostResetFields(
        initialDraft.name,
        initialDraft.email,
        initialDraft.subject,
        initialDraft.comment,
        initialDraft.deleteKey
    )
}

/**
 * Gemini 12-07 M-06 / r2 R2-M04: the attachment work of the posting form. [busy] while any is running (the send and
 * the attachment buttons wait); [newPick] numbers each choice so a later one wins over an earlier one finishing late.
 */
internal typealias ToshiakiPick = com.valoser.futacha.shared.util.ChangeRequest<com.valoser.futacha.shared.ui.picker.PostFormSlot>

/**
 * The form's attachment work: every change is asked for when the person acts ([newPick]: a picker opens, the shared
 * or pasted picture is taken, a compression is accepted, reset or discard), and only the newest one may name the
 * attachment ([isLatest]). The picker's read is counted from the moment the file comes back ([form]), and so is each
 * conversion and save that hands the attachment on ([follow]); [busy] holds the send meanwhile.
 */
internal class ToshiakiAttachmentWork(val form: com.valoser.futacha.shared.ui.picker.PostFormWork) {
    private val saves = androidx.compose.runtime.mutableStateListOf<Job>()

    val busy: Boolean get() = form.isWorking || saves.isNotEmpty()

    /** A new change of the attachment, asked for now. */
    fun newPick(): ToshiakiPick = form.ask()
    fun isLatest(pick: ToshiakiPick): Boolean = form.isLatest(pick)

    /** Counts [job] in [busy] until it ends, however it ends. */
    fun follow(job: Job): Job {
        saves += job
        job.invokeOnCompletion { saves.remove(job) }
        return job
    }
}

/**
 * The small-upload confirmation used by both compatibility posting screens.
 *
 * Keep this as a directly testable composable: both reference app use the
 * same title, field order and button labels, and deliberately ignore an
 * outside tap/back dismissal. Upload progress is shown by the separate
 * non-cancelable waiting dialog after [onSubmit] is invoked.
 */

@Composable
fun ToshiakiUpsUploadDialog(
    fileName: String,
    comment: String,
    deleteKey: String,
    onCommentChange: (String) -> Unit,
    onDeleteKeyChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit
) {
    val commentFocusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = {},
        modifier = Modifier.testTag("compat-ups-upload-dialog"),
        title = { Text("あぷ小アップロード") },
        text = {
            // Inside the window (E4-2): a dialog opened while locked appears
            // after the unlock, and only then takes focus and the keyboard.
            LaunchedEffect(fileName) {
                delay(150)
                commentFocusRequester.requestFocus()
                keyboard?.show()
            }
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("アップロードファイル")
                Text(fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextField(
                    value = comment,
                    onValueChange = { onCommentChange(fieldEdit(comment, it, TOSHIAKI_UPS_COMMENT_MAX_CHARS)) },
                    label = { Text("コメント") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(commentFocusRequester)
                )
                TextField(
                    value = deleteKey,
                    onValueChange = { onDeleteKeyChange(fieldEdit(deleteKey, it, TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH)) },
                    label = { Text("削除キー") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSubmit) { Text("送信する") }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text("キャンセル") }
        }
    ) }
}

/** Attachment block shared by thread creation and reply forms. */
@Composable
fun ToshiakiPostAttachmentPreview(
    attachment: ImageData,
    onImagePreview: () -> Unit,
    onVideoPreview: () -> Unit
) {
    val kind = toshiakiPostAttachmentKind(attachment.fileName)
    Column(
        modifier = Modifier.fillMaxWidth().testTag("compat-post-attachment-preview"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (kind) {
            ToshiakiPostAttachmentKind.IMAGE -> {
                // The reference fixes the width at 150dp. Landscape previews
                // preserve their ratio; portrait previews remain a 150dp square.
                // Decoding the header copies the bytes on iOS (up to 32 MB into
                // NSData); do it once per attachment, not per recomposition.
                val ratio = remember(attachment.bytes) {
                    toshiakiPostImageAspectRatio(attachment.bytes)?.coerceIn(1f, 20f) ?: 1f
                }
                AsyncImage(
                    model = attachment.bytes,
                    imageLoader = LocalFutachaImageLoader.current,
                    contentDescription = "添付画像をプレビュー",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .width(150.dp)
                        .aspectRatio(ratio)
                        .background(Color.Black)
                        .clickable(onClick = onImagePreview)
                        .testTag("compat-post-attachment-thumbnail")
                )
            }
            ToshiakiPostAttachmentKind.VIDEO -> {
                Image(
                    painter = painterResource(R.drawable.post_video_thumb),
                    contentDescription = "添付動画を開く",
                    modifier = Modifier
                        .size(100.dp)
                        .clickable(onClick = onVideoPreview)
                        .testTag("compat-post-attachment-thumbnail")
                )
            }
            ToshiakiPostAttachmentKind.UNSUPPORTED -> Unit
        }
        Text(
            attachment.fileName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(10.dp)
                .clickable(onClick = if (kind == ToshiakiPostAttachmentKind.VIDEO) onVideoPreview else onImagePreview)
                .testTag("compat-post-attachment-file-name")
        )
    }
}

internal enum class ToshiakiPostDraftField { NAME, EMAIL, SUBJECT, COMMENT, DELETE_KEY, ATTACHMENT }

@Composable
internal fun ToshiakiPostScreen(
    tab: ClassicTab,
    board: ClassicBoard,
    repository: BoardRepository?,
    httpClient: FutachaHttp? = null,
    store: ClassicStore,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    toolbarRefreshToken: Long = 0L,
    onPostSent: () -> Unit = {},
    preferences: Map<String, String>,
    appVersion: String,
    fileSystem: FileSystem?,
    onToolbarEdit: () -> Unit,
    isBuild: Boolean = false,
    onBuildCreated: (String?) -> Unit = {},
    onOpenDrawing: () -> Unit = {},
    onOpenHelp: () -> Unit = {},
    /** Outlives this screen: the draft is written and an attachment being kept finishes after it closes (L52). */
    lastingScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    /** Tells a send's failure once this screen has gone (L157); the screen tells it itself while it is shown. */
    onLastingNotice: ((String) -> Unit)? = null,
    onBack: () -> Unit
) {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    // The form's draft writes: a draft saved or removed as the form closes is written whole.
    val draftLastingWork = lastingScope ?: compositionLastingWork
    val ownerKey = if (isBuild) "build:${board.key}" else tab.key
    val scope = rememberCoroutineScope()
    val palette = LocalCompatibilityPalette.current
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // A delayed restore must not overwrite edits, including an edit back to empty.
    // Mutated/read on the UI thread; this is bookkeeping, not observable UI state.
    val editedDraftFields = remember(ownerKey) { mutableSetOf<ToshiakiPostDraftField>() }
    val postDraft = remember(ownerKey) {
        ToshiakiPostDraftState(
            initialDraftInitial = ClassicReplyDraft(tabKey = ownerKey, updatedAtEpochMillis = 0L),
        )
    }
    var name by postDraft.nameState
    var email by postDraft.emailState
    var subject by postDraft.subjectState
    // The comment lives in a TextFieldState: it keeps the IME composition and, unlike the
    // TextFieldValue field, hears which clause the IME is converting (iOS selectedRange,
    // Android composing spans), so only that clause is highlighted.
    val commentState = remember(ownerKey) { androidx.compose.foundation.text.input.TextFieldState() }
    val comment = commentState.text.toString()

    /**
     * Puts [text] in the comment; false when it was refused. A stored draft comes back whole, however long (cutting it
     * lost its end, and the draft saved 300 ms later kept the cut). Any other change that makes the comment longer than
     * the limit is refused whole: an addition (a file name, the device's details, what was spoken) was cut at the limit
     * and still said 「追記しました」.
     */
    fun replaceComment(
        text: String,
        selection: TextRange = TextRange(text.length),
        restoringDraft: Boolean = false
    ): Boolean {
        if (!toshiakiCommentTakes(commentState.text.length, text, restoringDraft)) return false
        if (!restoringDraft) editedDraftFields.add(ToshiakiPostDraftField.COMMENT)
        commentState.edit {
            replace(0, length, text)
            this.selection = TextRange(
                selection.start.coerceIn(0, text.length),
                selection.end.coerceIn(0, text.length)
            )
        }
        return true
    }
    var deleteKey by postDraft.deleteKeyState
    var attachment by postDraft.attachmentState
    var attachmentLocator by postDraft.attachmentLocatorState
    var initialDraft by postDraft.initialDraftState
    var initialAttachment by postDraft.initialAttachmentState
    var initialAttachmentLocator by postDraft.initialAttachmentLocatorState
    var draftLoaded by postDraft.draftLoadedState
    // The stored draft could not be read: the form is still used, its input kept (L51) and its help shown (L149).
    var draftLoadFailed by postDraft.draftLoadFailedState
    // Gemini 12-07 M-06 / r2 R2-M04: the attachment work still running, counted; the first one done no longer ends
    // the wait of the next, nor does a save end that of the compression handing it on.
    val formWork = com.valoser.futacha.shared.ui.picker.rememberPostFormWork("toshiaki:$ownerKey", draft = ownerKey)
    val attachmentWork = remember(formWork) { ToshiakiAttachmentWork(formWork) }
    val postSending = remember(ownerKey) { ToshiakiPostSendState() }
    var sending by postSending.sendingState
    // The send itself is counted in LocalPostingInFlight (begin/end around it, also after the screen went, L157);
    // reporting `sending` as well counted one send twice.
    var message by postSending.messageState
    /** Adds [addition] to the end of the comment, or says why it was not added (the comment would pass its limit). */
    fun appendToComment(addition: String): Boolean =
        replaceComment(appendCompatPostText(commentState.text.toString(), addition)).also { added ->
            if (!added) message = toshiakiCommentFullMessage(addition)
        }
    // Post failures stay until acknowledged (the transient notice below fades after 2.5 s).
    var postFailureMessage by postSending.postFailureMessageState

    fun launchScreenAction(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Job =
        scope.launchCompatScreenAction("CompatPost", { failure ->
            message = failure.toCompatUserMessage("操作に失敗しました")
        }, block)
    var pendingCompression by postSending.pendingCompressionState
    /** The pick that asked the compression question. */
    var pendingCompressionPick by remember { mutableStateOf<ToshiakiPick?>(null) }
    /** A video the board does not take, waiting for "あぷ小へ上げますか？" (aimg seq63), and the question. */
    var pendingVideoUps by postSending.pendingVideoUpsState
    /** The pick that asked the あぷ小 question: one replaced since is not answered (as the compression question). */
    var pendingVideoUpsPick by remember { mutableStateOf<ToshiakiPick?>(null) }
    var attachmentPreviewOpen by postSending.attachmentPreviewOpenState
    var overflowOpen by remember { mutableStateOf(false) }
    var toolbarOverflowOpen by remember { mutableStateOf(false) }
    var upsAttachment by postSending.upsAttachmentState
    var upsDialogOpen by postSending.upsDialogOpenState
    var upsComment by postSending.upsCommentState
    var upsDeleteKey by postSending.upsDeleteKeyState
    var upsUploadInProgress by postSending.upsUploadInProgressState
    var openingHelp by postSending.openingHelpState
    var discardConfirm by remember { mutableStateOf(false) }
    var sendConfirm by remember { mutableStateOf(false) }
    /** What the person confirmed: a change since does not go with the confirmation. */
    var sendConfirmedAs by remember { mutableStateOf<com.valoser.futacha.shared.ui.picker.PostFormConfirmation?>(null) }
    var postDestinationWarning by remember { mutableStateOf<String?>(null) }
    var toolbarItems by remember { mutableStateOf(reconcileCompatToolbar(ClassicToolbarSurface.POST, emptyList())) }
    var postingCapabilities by remember(board.canonicalUrl) {
        mutableStateOf(defaultBoardPostingCapabilities(board.canonicalUrl))
    }
    val attachmentLimitBytes = postingCapabilities.maxFileSizeBytes.toInt()
    val storedDeleteKey = rememberCompatPostDeleteKey(preferences, stateStore, board.originalUrl)

    // These read the form's state (commentState, not the composed comment): the writer run as the screen closes
    // was made in an earlier composition (L52).
    fun hasDraft(): Boolean = name.isNotEmpty() || email.isNotEmpty() || subject.isNotEmpty() ||
        commentState.text.isNotEmpty() || deleteKey.isNotEmpty() || attachment != null || attachmentLocator != null

    fun formDraft(now: Long) = ClassicReplyDraft(
        tabKey = if (isBuild) board.key else tab.key,
        name = name,
        email = email,
        subject = subject,
        comment = commentState.text.toString(),
        attachmentUri = attachmentLocator,
        attachmentIsHandwriting = attachment?.isHandwriting == true,
        deleteKey = deleteKey,
        updatedAtEpochMillis = now
    )

    suspend fun saveDraftRow(draft: ClassicReplyDraft) {
        draftLastingWork.async { if (isBuild) store.saveBuildDraft(draft.asBuildDraft(board.key)) else store.saveDraft(draft.copy(tabKey = tab.key)) }.await()
    }

    suspend fun persistCurrentDraftOrDelete() {
        if (hasDraft()) {
            saveDraftRow(formDraft(Clock.System.now().toEpochMilliseconds()))
        } else {
            draftLastingWork.async { if (isBuild) store.deleteBuildDraft(board.key) else store.deleteDraft(tab.key) }.await()
        }
    }

    // The attachment files the form no longer uses go only once a draft without them is saved (ToshiakiRetiredAttachments).
    val retiredAttachments = remember(ownerKey, fileSystem) {
        ToshiakiRetiredAttachments { locator ->
            val files = fileSystem
            if (files != null) {
                deleteCompatPostAttachment(files, locator, deleteContainer = true)
                    .onFailure { Logger.w("CompatPost", "Could not remove an attachment the form no longer uses") }
            }
        }
    }

    // After a draft that could not be read, only the fields the person edited go over what is stored now, read again
    // as it is saved; still unreadable, nothing is saved, and an empty form deletes nothing (L51). Before, every field of
    // the form was written, and the body and picture not read were lost. Once a draft is saved, the attachments it no
    // longer names go.
    suspend fun persistEditedFieldsOverStored(): Boolean {
        val stored = runSuspendCatchingPreservingCancellation {
            if (isBuild) store.loadBuildDraft(board.key)?.asReplyDraft(board.key) else store.loadDraft(tab.key)
        }.getOrElse { failure ->
            Logger.e("CompatPost", "The draft could not be read again; nothing was saved over it", failure)
            return false
        }
        val merged = toshiakiDraftOverUnreadStored(stored, formDraft(Clock.System.now().toEpochMilliseconds()), editedDraftFields)
        if (!merged.holdsAnything()) return false
        saveDraftRow(merged)
        // The stored draft is known now: the form takes the merged one, and later saves are the usual ones.
        name = merged.name
        email = merged.email
        subject = merged.subject
        if (merged.comment != commentState.text.toString()) replaceComment(merged.comment, TextRange(merged.comment.length), restoringDraft = true)
        deleteKey = merged.deleteKey
        if (ToshiakiPostDraftField.ATTACHMENT !in editedDraftFields) {
            attachmentLocator = merged.attachmentUri
            attachment = merged.attachmentUri?.let { locator ->
                fileSystem?.let { restoreCompatDraftAttachment(it, locator, merged.attachmentIsHandwriting) }
            }
        }
        initialDraft = merged
        draftLoadFailed = false
        draftLoaded = true
        return true
    }

    suspend fun persistDraftOfThisForm() {
        retiredAttachments.saveDraft(named = attachmentLocator, current = { attachmentLocator }) {
            when {
                draftLoaded -> { persistCurrentDraftOrDelete(); true }
                draftLoadFailed && editedDraftFields.isNotEmpty() -> persistEditedFieldsOverStored()
                else -> false
            }
        }
    }

    val postingInFlight = com.valoser.futacha.shared.ui.LocalPostingInFlight.current
    // While the same form's earlier screen is still sending (or keeping its attachment), this one waits before
    // offering the draft, which that send may already have posted (L157, L168).
    val attachmentSave = remember(ownerKey) { arrayOfNulls<Job>(1) }
    // A post being sent goes on when the screen is taken away (L47): the screen is then left alone, not navigated.
    val postSend = remember(ownerKey) { arrayOfNulls<Job>(1) }
    val screenPresent = remember(ownerKey) { booleanArrayOf(true) }
    // Closing the screen cancels its 300 ms autosave: the form is written once more as it is left, after an
    // attachment still being kept (L52: the last input and a just-picked attachment were lost) and after a post
    // being sent (a sent one has no draft any more; a failed one keeps it).
    val latestPersistDraftOfThisForm by rememberUpdatedState<suspend () -> Unit> { persistDraftOfThisForm() }
    DisposableEffect(ownerKey) {
        onDispose {
            screenPresent[0] = false
            val pendingAttachment = attachmentSave[0]
            val pendingSend = postSend[0]
            lastingScope?.launch {
                runSuspendCatchingPreservingCancellation {
                    pendingAttachment?.join()
                    pendingSend?.join()
                    latestPersistDraftOfThisForm()
                }.onFailure { failure -> Logger.e("CompatPost", "Draft persistence on leaving failed", failure) }
            }?.let { leaving -> ToshiakiPostWork.leave(ownerKey, leaving) }
        }
    }

    ToshiakiPostWorkRestoreEffect(
        postDraft = postDraft,
        board = board,
        editedDraftFields = editedDraftFields,
        fileSystem = fileSystem,
        focusRequester = focusRequester,
        isBuild = isBuild,
        keyboard = keyboard,
        postSending = postSending,
        ownerKey = ownerKey,
        replaceCommentFn = { text, selection, restoringDraft -> replaceComment(text, selection, restoringDraft) },
        store = store,
        storedDeleteKey = storedDeleteKey,
        tab = tab,
        comment = comment,
    )
    // The app ended while this form's post was being sent: it may be up already.
    com.valoser.futacha.shared.ui.picker.PostSendLeftoverNotice(store, toshiakiPostSendKey(board.originalUrl, isBuild, tab))
    // Preferences can arrive one frame after the form's draft. Fill the field once in that
    // case, while preserving a draft or an edit the user has already made.
    LaunchedEffect(ownerKey, storedDeleteKey, draftLoaded) {
        if (!draftLoaded || storedDeleteKey.isBlank() || deleteKey.isNotBlank() ||
            ToshiakiPostDraftField.DELETE_KEY in editedDraftFields
        ) return@LaunchedEffect
        deleteKey = storedDeleteKey
        initialDraft = initialDraft.copy(deleteKey = storedDeleteKey)
    }
    LaunchedEffect(toolbarRefreshToken) {
        runSuspendCatchingPreservingCancellation { store.loadToolbar(ClassicToolbarSurface.POST) }
            .onSuccess { toolbarItems = it }
            .onFailure { failure ->
                Logger.e("CompatPost", "Toolbar load failed", failure)
                message = "ツールバー設定を読み込めませんでした"
            }
    }
    LaunchedEffect(repository, board.originalUrl, isBuild, tab.threadNo) {
        postingCapabilities = runSuspendCatchingPreservingCancellation {
            repository?.getPostingCapabilities(board.originalUrl, if (isBuild) null else tab.threadNo)
        }.getOrNull() ?: defaultBoardPostingCapabilities(board.canonicalUrl)
    }
    LaunchedEffect(name, email, subject, comment, deleteKey, attachment, attachmentLocator, draftLoaded, draftLoadFailed) {
        if (!draftLoaded && !draftLoadFailed) return@LaunchedEffect
        delay(300)
        try {
            latestPersistDraftOfThisForm()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e("CompatPost", "Draft persistence failed", failure)
            message = "下書きを保存できませんでした"
        }
    }
    // As the app's own notices: a long one stays longer, and the time runs only while the app is unlocked (L51: every
    // notice went after 2.5 seconds, also behind the lock screen).
    val isAppUnlocked = com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked.current
    with(postSending.messageState) { EndsAfter(running = isAppUnlocked) { toshiakiAppNoticeMillis(it) } }

    fun leave() {
        keyboard?.hide()
        onBack()
    }

    // Each attachment is kept in a folder of its own, which goes with it (L64: empty folders were left behind), once a
    // draft without it is saved.
    fun clearAttachment() {
        editedDraftFields.add(ToshiakiPostDraftField.ATTACHMENT)
        retiredAttachments.retire(attachmentLocator)
        attachmentLocator = null
        attachment = null
    }

    /** Names [selected] the attachment for [pick]; [outcome] is told true once it is, false when it is not. */
    fun persistAcceptedAttachment(
        selected: SanitizedAttachment,
        pick: ToshiakiPick,
        onKept: (String) -> Unit = {},
        outcome: kotlinx.coroutines.CompletableDeferred<Boolean> = kotlinx.coroutines.CompletableDeferred(),
    ) {
        // Gemini 12-07 r2 R2-M04: a choice made after this one is the attachment, whichever finishes first.
        if (!attachmentWork.isLatest(pick)) { outcome.complete(false); return }
        val localFileSystem = fileSystem
        if (localFileSystem == null) {
            editedDraftFields.add(ToshiakiPostDraftField.ATTACHMENT)
            attachmentLocator = null
            attachment = selected
            outcome.complete(true)
            return
        }
        // Kept on even when the screen closes meanwhile; the draft written then waits for it (L52).
        val save = (lastingScope ?: compositionLastingWork).asScope.launchCompatScreenAction("CompatPost", { failure ->
            message = failure.toCompatUserMessage("操作に失敗しました")
        }) {
            try { persistCompatPostAttachment(localFileSystem, ownerKey, selected.image)
                .onSuccess { persistedLocator ->
                    if (!attachmentWork.isLatest(pick)) {
                        if (persistedLocator != attachmentLocator) {
                            deleteCompatPostAttachment(localFileSystem, persistedLocator, deleteContainer = true)
                        }
                        outcome.complete(false)
                        return@onSuccess
                    }
                    editedDraftFields.add(ToshiakiPostDraftField.ATTACHMENT)
                    // The new file exists before the form names it; the one it replaces goes after the next draft.
                    val replaced = attachmentLocator
                    attachmentLocator = persistedLocator
                    attachment = selected
                    retiredAttachments.named(persistedLocator)
                    if (replaced != persistedLocator) retiredAttachments.retire(replaced)
                    onKept(persistedLocator)
                    outcome.complete(true)
                }
                .onFailure { error ->
                    if (attachmentWork.isLatest(pick)) clearAttachment()
                    message = "添付ファイルを一時保存できませんでした: ${error.message.orEmpty()}"
                }
            } finally { outcome.complete(false) }
        }
        attachmentSave[0] = attachmentWork.follow(save)
    }

    // The あぷ小 pick has pickers of its own: a pick left without a choice left an "あぷ小 mode" behind, which then
    // took the next attachment, a shared image too, as an upload (L49).
    // Run within the pick's own read: picking again cancels this one, so an older picture never opens the dialog last.
    suspend fun acceptUpsAttachment(picked: ImageData, pick: ToshiakiPick) {
        // Gemini 12-07 r2 R2-M02: a failure (a picture too large to go through in memory) is told, not a crash.
        runSuspendCatchingPreservingCancellation {
            // S-1 (owner 2026-12-06): the place goes, in place; the picture is otherwise uploaded as before.
            // SanitizedAttachment step 2: what the strip cannot finish is redrawn; one that cannot be is told as a failure.
            val located = SanitizedAttachment.locationOnly(picked).getOrThrow()
            val prepared = prepareCompatUpsUpload(located).getOrNull()
            if (prepared == null) {
                message = "ファイルサイズ超過です\n3000KBまで"
                return@runSuspendCatchingPreservingCancellation
            }
            // A newer あぷ小 pick (the other of its two pickers too) replaced this one: its dialog is not opened.
            if (!formWork.isLatest(pick)) return@runSuspendCatchingPreservingCancellation
            if (prepared.shrunk) message = TOSHIAKI_UPS_SHRUNK_NOTICE
            val selected = prepared.image
            upsAttachment = selected
            // The reference dialog starts with an empty upload comment and
            // the globally remembered deletion key, not the post body or a
            // not-yet-saved edit in the posting form.
            val initialFields = toshiakiUpsUploadInitialFields(storedDeleteKey)
            upsComment = initialFields.comment
            upsDeleteKey = initialFields.deleteKey
            upsDialogOpen = true
        }.onFailure { failure -> message = failure.toCompatUserMessage("操作に失敗しました") }
    }

    fun acceptLocatedAttachmentInto(selected: SanitizedAttachment, pick: ToshiakiPick, outcome: kotlinx.coroutines.CompletableDeferred<Boolean>) {
        // A newer pick takes an earlier question's place: its answer, given late, would act on the file before. A pick that
        // ends in a question or a refusal takes the earlier attachment off, as one whose conversion fails does: the person
        // chose to replace it, and a send went with the attachment they had replaced.
        pendingVideoUps = null
        pendingVideoUpsPick = null
        pendingCompression = null
        pendingCompressionPick = null
        val upsOffer = toshiakiVideoUpsOffer(selected.image, postingCapabilities.supportedExtensions,
            com.valoser.futacha.shared.site.boardSiteOf(board.originalUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE,
            attachmentAllowed = isBuild || postingCapabilities.replyAttachmentsAllowed)
        when (upsOffer) {
            is ToshiakiVideoUpsOffer.Offer -> {
                clearAttachment()
                pendingVideoUps = selected to upsOffer.message
                pendingVideoUpsPick = pick
                outcome.complete(false)
                return
            }
            is ToshiakiVideoUpsOffer.Refuse -> { clearAttachment(); message = upsOffer.message; outcome.complete(false); return }
            null -> Unit
        }
        if (!isBuild && !postingCapabilities.replyAttachmentsAllowed && !selected.isHandwriting) {
            clearAttachment()
            message = "この板の返信は通常の添付に対応していません。お手書きはお絵描きから選択できます"
            outcome.complete(false)
            return
        }
        val decision = decideCompatPostAttachment(
                attachment = selected.image,
                maxBytes = attachmentLimitBytes,
                supportedExtensions = postingCapabilities.supportedExtensions
            )
        when (decision) {
            ToshiakiPostAttachmentDecision.Accept -> persistAcceptedAttachment(selected, pick, outcome = outcome)
            ToshiakiPostAttachmentDecision.AskImageCompression -> {
                message = toshiakiPostAttachmentDecisionMessage(decision, selected.fileName, attachmentLimitBytes)
                // The question belongs to this pick: one replaced since is not answered.
                clearAttachment()
                pendingCompression = selected
                pendingCompressionPick = pick
                outcome.complete(false)
            }
            ToshiakiPostAttachmentDecision.ConvertToJpeg -> {
                message = toshiakiPostAttachmentDecisionMessage(decision, selected.fileName, attachmentLimitBytes)
                val _ = attachmentWork.follow(launchScreenAction {
                    try {
                        SanitizedAttachment.metadataDropped(selected.image, attachmentLimitBytes, forceJpeg = true, stripGifMetadata = false)
                            .onSuccess { persistAcceptedAttachment(it, pick, outcome = outcome) }
                            .onFailure {
                                if (attachmentWork.isLatest(pick)) clearAttachment()
                                message = "JPEGに変換できませんでした: ${it.message.orEmpty()}"
                            }
                    } finally {
                        if (!outcome.isCompleted && attachmentSave[0]?.isActive != true) outcome.complete(false)
                    }
                })
            }
            else -> { clearAttachment(); message = toshiakiPostAttachmentDecisionMessage(decision, selected.fileName, attachmentLimitBytes); outcome.complete(false) }
        }
    }

    /** The board's decision on [selected] for [pick]; the answer is told true once it is the attachment. */
    fun acceptLocatedAttachment(selected: SanitizedAttachment, pick: ToshiakiPick): kotlinx.coroutines.Deferred<Boolean> {
        val outcome = kotlinx.coroutines.CompletableDeferred<Boolean>()
        if (!attachmentWork.isLatest(pick)) { outcome.complete(false); return outcome }
        acceptLocatedAttachmentInto(selected, pick, outcome)
        return outcome
    }

    /**
     * Takes [picked] for [pick] inside the pick's own change. S-1 (owner 2026-12-06: 「位置情報は消そう」, invisibly): the
     * place it was taken goes first, in place (same size, pixels and orientation), then the board decides as before; the
     * send waits meanwhile. True once it is the attachment; false when it is refused, fails, asks first, or a newer
     * change replaced it.
     */
    suspend fun takeAttachment(picked: ImageData, pick: ToshiakiPick): Boolean {
        // Gemini 12-07 r2 R2-M02: a failure (a picture too large to go through in memory) is told and the picture left
        // out, not a crash. R2-M04: a picture chosen after this one is the attachment, whichever is ready first.
        val selected = runSuspendCatchingPreservingCancellation { SanitizedAttachment.locationOnly(picked).getOrThrow() }
            .getOrElse { failure ->
                if (attachmentWork.isLatest(pick)) clearAttachment()
                message = failure.toCompatUserMessage("操作に失敗しました")
                return false
            }
        if (!attachmentWork.isLatest(pick)) return false
        return acceptLocatedAttachment(selected, pick).await()
    }

    /** A picture handed over by a tap (the shared one): its change is asked now and runs apart. */
    fun acceptAttachment(picked: ImageData) {
        val pick = attachmentWork.newPick()
        var taken = false
        val work = formWork.start(scope, pick) { taken = takeAttachment(picked, pick) }
        // Refused, failed, asked about and declined, or the form left meanwhile (also before the work began): offered
        // again, so another board's form can still take it.
        fun offerAgainUnlessTaken() { if (!taken) com.valoser.futacha.shared.ui.board.IncomingSharedAttachment.putBack(picked) }
        if (work == null) offerAgainUnlessTaken() else work.invokeOnCompletion { offerAgainUnlessTaken() }
    }

    val clipboardPaste = com.valoser.futacha.shared.ui.picker.rememberPostClipboardPaste(
        work = formWork,
        onImage = { image, pick -> val _ = takeAttachment(image, pick) }, onError = { message = it }
    )
    // The one check of "the form is at work" for every command (ToshiakiPostCommands) and the paste of the pickers.
    // An upload to あぷ小 is a send too: moving away cut it with the file already public and its name nowhere.
    com.valoser.futacha.shared.ui.ReportPostingInFlight(upsUploadInProgress)
    fun postBusy(): Boolean = sending || attachmentWork.busy || upsUploadInProgress || clipboardPaste.busy || openingHelp
    // Reset, discard and send start the form over: work asked for before (the network info) writes nothing into it,
    // and an attachment chosen before is not put back.
    val rounds = remember(ownerKey) { ToshiakiPostRounds() }
    fun startFormOver(): ToshiakiPick {
        rounds.startOver()
        // What あぷ小 adds to the body is started over too: an upload asked for before adds no name to the new form.
        val _ = formWork.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
        return attachmentWork.newPick()
    }
    fun pasteImage() {
        if (postBusy()) return
        if (!isBuild && !postingCapabilities.replyAttachmentsAllowed) {
            message = "この板の返信は通常の添付に対応していません。お手書きはお絵描きから選択できます"
        } else clipboardPaste.paste()
    }

    val isAimogeBoard = remember(board.originalUrl) {
        com.valoser.futacha.shared.site.boardSiteOf(board.originalUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE
    }
    val aimogeExtrasOwner = rememberAimogeExtrasOwner(
        attachment, ownerKey, board.originalUrl, matchContent = true,
        kept = rememberAimogeExtrasKeptIn(fileSystem, board.originalUrl, "toshiaki:$ownerKey")
    ) { message = it }
    val launchMultiplePicker = com.valoser.futacha.shared.ui.board.rememberMultipleImagePickerLauncher(
        maxCount = toshiakiMultiPickMax(isAimogeBoard),
        maxBytes = POST_ATTACHMENT_MAX_BYTES,
        work = formWork,
        restGoWithTheFirst = isAimogeBoard,
        firstIsTheAttachment = {
            attachment == null && attachmentLocator == null && (isBuild || postingCapabilities.replyAttachmentsAllowed)
        },
        onSelectionError = { message = it },
        // Runs as the pick's change, asked for as the picker opened: what the form had then decides where they go.
        onImagesSelected = { picked, notice, pick ->
            if (!upsUploadInProgress) {
                upsUploadInProgress = true
                try {
                    val client = httpClient
                    // S-1: all of them lose their place first - the attachment, the あいもげ pictures, the あぷ小 ones.
                    // Design 2-2: once, here; the 2nd and 3rd and the あぷ小 ones go as they are, the first to the form.
                    // Owner 2026-12-07: one at a time, each waiting in a temp file again (locateCompatPickedPictures).
                    val located = locateCompatPickedPictures(picked)
                    message = applyCompatPreparedPictures(
                        located, attachment, isBuild || postingCapabilities.replyAttachmentsAllowed, isAimogeBoard, board.originalUrl,
                        // Taken only once the form named it the attachment (G13); a failure is told by the form.
                        setAttachment = { image -> takeAttachment(image, pick) },
                        upload = client?.takeUnless { pick.fromEndedProcess }?.let { c -> { image -> uploadCompatUps(c, image, "", deleteKey.ifBlank { storedDeleteKey }, appVersion).getOrThrow() } },
                        // Through the pick's own change: a form started over since keeps its body, and the name is told.
                        appendName = { name ->
                            var added = false
                            formWork.commitNow(pick) { added = appendToComment(name) } && added
                        },
                        isLatest = { attachmentWork.isLatest(pick) },
                        owner = aimogeExtrasOwner,
                        notice = notice
                    )
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // any step's failure is told; a cancel goes on
                    message = failure.toCompatUserMessage("操作に失敗しました")
                } finally {
                    upsUploadInProgress = false
                }
            } else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { picked.forEach(com.valoser.futacha.shared.util.PickedPicture::discard) }
        }
    )

    val launchAttachmentPicker = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = formWork,
        // reference app uses ACTION_GET_CONTENT + CATEGORY_OPENABLE in both posting
        // modes and reuses the component selected by a toolbar long press.
        preference = AttachmentPickerPreference.COMPAT_REFERENCE_GET_CONTENT,
        mimeType = "*/*",
        maxBytes = POST_ATTACHMENT_MAX_BYTES,
        onImageSelected = { image, pick -> val _ = takeAttachment(image, pick) },
        onSelectionError = { message = it },
        onPasteImage = { pasteImage() }
    )
    val launchAttachmentChooser = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = formWork,
        preference = AttachmentPickerPreference.ALWAYS_ASK,
        mimeType = "*/*",
        maxBytes = POST_ATTACHMENT_MAX_BYTES,
        onImageSelected = { image, pick -> val _ = takeAttachment(image, pick) },
        onSelectionError = { message = it },
        onPasteImage = { pasteImage() }
    )
    val launchUpsPicker = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = formWork,
        piece = com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD,
        preference = AttachmentPickerPreference.COMPAT_REFERENCE_GET_CONTENT,
        mimeType = "*/*",
        maxBytes = TOSHIAKI_UPS_PICKER_MAX_BYTES,
        onImageSelected = { image, pick -> acceptUpsAttachment(image, pick) },
        onSelectionError = { message = it }
    )
    val launchUpsChooser = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = formWork,
        piece = com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD,
        preference = AttachmentPickerPreference.ALWAYS_ASK,
        mimeType = "*/*",
        maxBytes = TOSHIAKI_UPS_PICKER_MAX_BYTES,
        onImageSelected = { image, pick -> acceptUpsAttachment(image, pick) },
        onSelectionError = { message = it }
    )
    fun attachmentCommand(explicitChooser: Boolean = false) {
        // A draft's picture that could not be read is named without being held: it is taken off too, as its notice says.
        if (attachment != null || attachmentLocator != null) {
            // Taking it off is the newest change: a pick still read or saved does not put a picture back.
            val _ = formWork.commitNow(attachmentWork.newPick()) { clearAttachment() }
        } else if (!isBuild && !postingCapabilities.replyAttachmentsAllowed) {
            message = "この板の返信は通常の添付に対応していません。お手書きはお絵描きから選択できます"
        } else if (explicitChooser) {
            launchAttachmentChooser()
        } else {
            launchAttachmentPicker()
        }
    }

    fun upsUploadCommand(explicitChooser: Boolean = false) {
        if (httpClient == null) {
            message = "あぷ小連携を初期化できませんでした"
        } else if (upsUploadInProgress) {
            message = "アップロード中です"
        } else {
            if (explicitChooser) launchUpsChooser() else launchUpsPicker()
        }
    }

    fun postValidationError(): String? = when {
        repository == null -> "通信機能を初期化できませんでした"
        comment.isBlank() && attachment == null -> "コメントが空白です"
        deleteKey.isBlank() -> "削除キーを入力して下さい"
        else -> null
    }

    fun sendPost() {
        sendToshiakiPost(
            postDraft = postDraft,
            attachmentWork = attachmentWork,
            board = board,
            clipboardPaste = clipboardPaste,
            comment = comment,
            fileSystem = fileSystem,
            isBuild = isBuild,
            lastingScope = lastingScope ?: compositionLastingWork,
            leave = { leave() },
            postSending = postSending,
            onBuildCreated = onBuildCreated,
            onLastingNotice = onLastingNotice,
            onPostSent = onPostSent,
            postSend = postSend,
            postValidationError = { postValidationError() },
            postingInFlight = postingInFlight,
            preferences = preferences,
            repository = repository,
            scope = scope,
            screenPresent = screenPresent,
            stateStore = stateStore,
            store = store,
            tab = tab,
        )
    }
    fun requestSend() {
        rounds.startOver()
        val destinationWarning = toshiakiPostDestinationWarning(
                boardUrl = board.originalUrl,
                comment = comment,
                enabled = preferences.classicPreferenceValue(
                    "control", "controlPostDestinationConfirm", "板名の誤投稿確認"
                ) == "ON"
            )
        if (destinationWarning != null) {
            postDestinationWarning = destinationWarning
            return
        }
        if (
            preferences.classicPreferenceValue("control", "controlPostConfirm", "送信時の確認") == "OFF"
        ) {
            sendPost()
        } else {
            sendConfirmedAs = formWork.confirmation()
            sendConfirm = true
        }
    }
    fun openHelp() {
        if (!(draftLoaded || draftLoadFailed) || postBusy() || pendingCompression != null) return
        overflowOpen = false
        openingHelp = true
        launchScreenAction {
            try {
                // Help replaces this form, cancelling its delayed autosave. Persist the latest draft first (audit M44).
                persistDraftOfThisForm()
                keyboard?.hide()
                onOpenHelp()
            } finally {
                openingHelp = false
            }
        }
    }
    val postActions: Map<String, () -> Unit> = mapOf(
        "send" to { requestSend() },
        "attach" to { attachmentCommand() },
        "pallete" to {
            launchScreenAction {
                persistDraftOfThisForm()
                keyboard?.hide()
                onOpenDrawing()
            }
        },
        "sio" to { upsUploadCommand() },
        "voice_input" to {},
        "network_info" to {
            launchScreenAction {
                // A reset, a discard or a send since it was asked: the answer is not for this form any more. Read the
                // actual state after the suspension, not this composition's String.
                rounds.answerFor({ fetchCompatPostNetworkInfo(httpClient, "Futacha/$appVersion") }) { info ->
                    val _ = appendToComment(info)
                }
            }
        },
        "model_info" to { val _ = appendToComment(toshiakiPostDeviceInfo(appVersion)) },
        "reset" to {
            val pick = startFormOver()
            editedDraftFields.addAll(ToshiakiPostDraftField.entries)
            val resetFields = toshiakiPostResetFields(isBuild, deleteKey, initialDraft)
            name = resetFields.name
            email = resetFields.email
            subject = resetFields.subject
            replaceComment(resetFields.comment, restoringDraft = true)
            deleteKey = resetFields.deleteKey
            val restored = if (isBuild) null else initialAttachment
            message = null
            when {
                restored == null -> { val _ = formWork.commitNow(pick) { clearAttachment() } }
                fileSystem == null -> { val _ = formWork.commitNow(pick) { attachment = restored; attachmentLocator = initialAttachmentLocator } }
                // Still the file the form was opened with: nothing to keep again.
                attachmentLocator != null && attachmentLocator == initialAttachmentLocator -> { val _ = formWork.commitNow(pick) { attachment = restored } }
                // The opening file may be gone (it went with the attachment that replaced it). Kept again from the
                // bytes, as a chosen attachment is: in the lasting scope the leaving draft waits for, and named by the
                // form only once the new file exists. Until then the form keeps the file it has.
                else -> persistAcceptedAttachment(restored, pick, onKept = { initialAttachmentLocator = it })
            }
        },
        "discard" to { if (hasDraft()) discardConfirm = true else leave() }
    )
    val launchSpeechRecognizer = rememberCompatSpeechRecognizer(
        onResult = { recognized -> val _ = appendToComment(normalizeCompatSpeechResult(recognized)) },
        onError = { message = it }
    )
    val launchVideoPreview = rememberCompatVideoAttachmentPreviewLauncher { message = it }
    val postCommands = ToshiakiPostCommands({ postBusy() }, postActions + mapOf(
        "voice_input" to launchSpeechRecognizer,
        "attach_chooser" to { attachmentCommand(explicitChooser = true) },
        "sio_chooser" to { upsUploadCommand(explicitChooser = true) },
        "paste" to { pasteImage() },
    ) + listOfNotNull(launchMultiplePicker?.let { "multi_pick" to it }))
    val formScrollState = rememberScrollState()
    val postTextFieldColors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = palette.inputCursor,
        unfocusedIndicatorColor = palette.divider,
        // Black uses black chrome but a white colorAccent in reference app.
        // Cursor visibility therefore follows the dedicated input token.
        cursorColor = palette.inputCursor,
        focusedTextColor = palette.text,
        unfocusedTextColor = palette.text,
        focusedLabelColor = palette.uiPrimaryText,
        unfocusedLabelColor = palette.uiPrimaryText,
        focusedPlaceholderColor = palette.uiPrimaryText,
        unfocusedPlaceholderColor = palette.uiPrimaryText
    )

    ToshiakiPostImePolicyEffect()
    // WaitingDialogFragment in both reference app is explicitly non-cancelable.
    // Consume Back while sending/uploading, or while saving the draft before Help replaces this screen.
    BackHandler(enabled = sending || upsUploadInProgress || openingHelp) {}

    ToshiakiPostBody(
        acceptAttachment = { acceptAttachment(it) },
        postDraft = postDraft,
        postSending = postSending,
        attachmentWork = attachmentWork,
        clipboardPaste = clipboardPaste,
        comment = comment,
        commentState = commentState,
        editedDraftFields = editedDraftFields,
        focusRequester = focusRequester,
        formScrollState = formScrollState,
        isBuild = isBuild,
        launchVideoPreview = launchVideoPreview,
        leaveFn = { leave() },
        onToolbarEdit = onToolbarEdit,
        openHelpFn = { openHelp() },
        overflowOpenRef = StateRef({ overflowOpen }, { overflowOpen = it }),
        palette = palette,
        postTextFieldColors = postTextFieldColors,
        postingCapabilitiesRef = StateRef({ postingCapabilities }, { postingCapabilities = it }),
        preferences = preferences,
        commands = postCommands,
        tab = tab,
        toolbarItemsRef = StateRef({ toolbarItems }, { toolbarItems = it }),
        toolbarOverflowOpenRef = StateRef({ toolbarOverflowOpen }, { toolbarOverflowOpen = it }),
    )

    pendingVideoUps?.let { (video, question) ->
        com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { pendingVideoUps = null; pendingVideoUpsPick = null },
                title = { Text(TOSHIAKI_VIDEO_UPS_TITLE) },
                text = { Text(question) },
                confirmButton = {
                    androidx.compose.material3.TextButton(modifier = Modifier.testTag("compat-video-ups-ok"), onClick = {
                        pendingVideoUps = null
                        val asked = pendingVideoUpsPick
                        pendingVideoUpsPick = null
                        // Only the video the newest pick asked about goes up.
                        if (asked == null || !attachmentWork.isLatest(asked)) return@TextButton
                        if (!upsUploadInProgress) {
                            upsUploadInProgress = true
                            // The upload is the newest change of what あぷ小 adds to the body: a reset since keeps it empty.
                            val pick = formWork.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
                            launchScreenAction {
                                try {
                                    val client = httpClient
                                    var notAdded: String? = null
                                    var tooLong: String? = null
                                    val told = uploadCompatVideoToUps(video,
                                        client?.let { c -> { v -> uploadCompatUps(c, v, "", deleteKey.ifBlank { storedDeleteKey }, appVersion).getOrThrow() } },
                                        appendName = { name ->
                                            val committed = formWork.commitNow(pick) {
                                                if (!replaceComment(appendCompatPostText(commentState.text.toString(), name))) tooLong = name
                                            }
                                            if (!committed) notAdded = name
                                            committed && tooLong == null
                                        })
                                    message = notAdded?.let { "$it をあぷ小へ上げましたが、入力をやり直したので本文には足していません" }
                                        ?: tooLong?.let { toshiakiUploadedButCommentFullMessage(it) } ?: told
                                } finally {
                                    upsUploadInProgress = false
                                }
                            }
                        }
                    }) { Text("OK") }
                },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { pendingVideoUps = null; pendingVideoUpsPick = null }) { Text("キャンセル") } }
            )
        }
    }
    pendingCompression?.let { oversizedImage ->
        ToshiakiPostImageCompressConfirmation(
            onCompress = {
                pendingCompression = null
                // The question belongs to the pick that asked it: one replaced since (another pick, a removal, a reset)
                // is not answered.
                val asked = pendingCompressionPick
                pendingCompressionPick = null
                if (asked == null || !attachmentWork.isLatest(asked)) return@ToshiakiPostImageCompressConfirmation
                // Compression can take seconds; sending meanwhile would post without the attachment.
                val pick = attachmentWork.newPick()
                val _ = formWork.start(scope, pick) {
                    SanitizedAttachment.metadataDropped(
                        oversizedImage.image,
                        attachmentLimitBytes,
                        stripGifMetadata = false
                    ).onSuccess {
                        val outcome = kotlinx.coroutines.CompletableDeferred<Boolean>()
                        persistAcceptedAttachment(it, pick, outcome = outcome)
                        val _ = outcome.await()
                    }.onFailure { message = "画像を圧縮できませんでした: ${it.message.orEmpty()}" }
                }
            },
            onCancel = { pendingCompression = null }
        )
    }
    if (attachmentPreviewOpen) {
        val previewAttachment = attachment
        if (previewAttachment == null || toshiakiPostAttachmentKind(previewAttachment.fileName) != ToshiakiPostAttachmentKind.IMAGE) {
            attachmentPreviewOpen = false
        } else {
            com.valoser.futacha.shared.ui.board.ZoomableAttachmentPreviewDialog(
                bytes = previewAttachment.bytes,
                contentDescription = "添付画像プレビュー",
                onClose = { attachmentPreviewOpen = false }
            )
        }
    }

    if (upsDialogOpen) {
        val selected = upsAttachment
        if (selected != null) {
            ToshiakiUpsUploadDialog(
                fileName = selected.fileName,
                comment = upsComment,
                deleteKey = upsDeleteKey,
                onCommentChange = { upsComment = it },
                onDeleteKeyChange = { upsDeleteKey = it },
                onSubmit = submit@{
                    // The dialog closes on the next frame; ignore a second tap before that (E-13).
                    if (upsUploadInProgress) return@submit
                    val client = httpClient
                    upsDialogOpen = false
                    if (client == null) {
                        message = "あぷ小連携を初期化できませんでした"
                        upsAttachment = null
                    } else {
                        upsUploadInProgress = true
                        val pick = formWork.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
                        launchScreenAction {
                            try {
                                uploadCompatUps(
                                    client = client,
                                    attachment = selected,
                                    comment = upsComment,
                                    deleteKey = upsDeleteKey,
                                    appVersion = appVersion
                                ).onSuccess { fileName ->
                                    // A reset since the upload began keeps its body: the name is told instead.
                                    var added = false
                                    message = if (formWork.commitNow(pick) { added = replaceComment(appendCompatPostText(commentState.text.toString(), fileName)) }) {
                                        if (added) "${fileName}を追記しました" else toshiakiUploadedButCommentFullMessage(fileName)
                                    } else "$fileName をあぷ小へ上げましたが、入力をやり直したので本文には足していません"
                                }.onFailure { error ->
                                    message = error.message ?: "あぷ小へのアップロードに失敗しました"
                                }
                            } finally {
                                upsAttachment = null
                                upsUploadInProgress = false
                            }
                        }
                    }
                },
                onCancel = {
                    upsDialogOpen = false
                    upsAttachment = null
                }
            )
        }
    }

    postFailureMessage?.let { failureMessage ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { postFailureMessage = null },
            text = { Text(failureMessage) },
            confirmButton = { TextButton(onClick = { postFailureMessage = null }) { Text("OK") } }
        ) }
    }
    if (discardConfirm) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { discardConfirm = false },
            title = { Text("投稿内容の破棄") },
            text = { Text("本当によろしいですか？") },
            confirmButton = {
                TextButton(onClick = {
                    discardConfirm = false
                    val _ = startFormOver()
                    editedDraftFields.addAll(ToshiakiPostDraftField.entries)
                    name = ""; email = ""; subject = ""; val _ = replaceComment(""); deleteKey = ""
                    clearAttachment()
                    launchScreenAction {
                        // The draft goes first, then the files it named: never a saved draft naming a removed file.
                        draftLastingWork.async { if (isBuild) store.deleteBuildDraft(board.key) else store.deleteDraft(tab.key) }.await()
                        retiredAttachments.draftDeleted { attachmentLocator }
                        leave()
                    }
                }) { Text("破棄する") }
            },
            dismissButton = { TextButton(onClick = { discardConfirm = false }) { Text("キャンセル") } }
        ) }
    }
    if (sendConfirm) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { sendConfirm = false },
            title = { Text("投稿の確認") },
            text = { Text("本当によろしいですか？") },
            confirmButton = {
                TextButton(onClick = {
                    sendConfirm = false
                    val asConfirmed = sendConfirmedAs
                    if (asConfirmed != null && formWork.isAsConfirmed(asConfirmed)) sendPost()
                    else message = com.valoser.futacha.shared.ui.picker.POST_FORM_CHANGED_SINCE_CONFIRMATION
                }) { Text("送信する") }
            },
            dismissButton = { TextButton(onClick = { sendConfirm = false }) { Text("キャンセル") } }
        ) }
    }
    postDestinationWarning?.let { warning ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { postDestinationWarning = null },
            title = { Text("投稿先の確認") },
            text = { Text(warning) },
            confirmButton = {
                TextButton(onClick = {
                    postDestinationWarning = null
                    if (preferences.classicPreferenceValue("control", "controlPostConfirm", "送信時の確認") == "OFF") {
                        sendPost()
                    } else {
                        sendConfirmedAs = formWork.confirmation()
            sendConfirm = true
                    }
                }) { Text("確認して続行") }
            },
            dismissButton = {
                TextButton(onClick = { postDestinationWarning = null }) { Text("キャンセル") }
            }
        ) }
    }
    if (toolbarOverflowOpen) {
        SecondaryToolbarOverflowPopup(
            surface = ClassicToolbarSurface.POST,
            items = toolbarItems,
            commands = postCommands,
            onDismiss = { toolbarOverflowOpen = false }
        )
    }
}

@Composable
fun ToshiakiPostImageCompressConfirmation(
    onCompress: () -> Unit,
    onCancel: () -> Unit
) {
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = {},
        title = { Text("確認") },
        text = { Text("画像をリサイズしますか？") },
        confirmButton = {
            TextButton(onClick = onCompress) { Text("圧縮する") }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text("キャンセル") }
        }
    ) }
}

@Composable
internal fun SecondaryToolbarOverflowPopup(
    surface: ClassicToolbarSurface,
    items: List<ClassicToolbarItem>,
    commands: ToshiakiPostCommands,
    onDismiss: () -> Unit
) {
    val inactive = classicToolbarMenuItems(items.sortedBy(ClassicToolbarItem::position))
    ToshiakiBottomPopup(
        alignment = Alignment.BottomEnd,
        testTag = "compat-post-toolbar-overflow-popup",
        onDismiss = onDismiss
    ) {
        TextButton(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = commands.enabled("paste"),
            onClick = { onDismiss(); commands.run("paste") }) {
            Text("画像を貼り付け", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Start)
        }
        inactive.forEach { item ->
            TextButton(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                enabled = commands.enabled(item.key),
                onClick = {
                    onDismiss()
                    commands.run(item.key)
                }
            ) {
                // reference app inflates a native PopupMenu here.  Its rows are
                // text-only; placing the 192px toolbar artwork in this menu
                // made every row and the whole popup several times too large.
                Text(
                    text = toshiakiToolbarLabel(surface, item.key),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Start
                )
            }
        }
    }
}

/**
 * The work a post screen leaves running when it goes (its last draft write, which waits for its attachment and its
 * send), per form (L157, L168). The same form opened again waits for it before reading its draft. Main thread only.
 */
internal object ToshiakiPostWork {
    private val leaving = mutableMapOf<String, Job>()

    fun leave(ownerKey: String, job: Job) {
        leaving.entries.removeAll { !it.value.isActive }
        leaving[ownerKey] = job
    }

    fun previous(ownerKey: String): Job? = leaving[ownerKey]?.takeIf { it.isActive }
}
