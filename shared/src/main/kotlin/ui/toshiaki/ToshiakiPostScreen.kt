@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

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
internal val toshiakiSecondarySageTokenRegex = Regex("(^|\\p{IsWhite_Space})sage($|\\p{IsWhite_Space})", RegexOption.IGNORE_CASE)
internal const val TOSHIAKI_POST_NAME_MAX_CHARS = 100
internal const val TOSHIAKI_POST_EMAIL_MAX_CHARS = 100
internal const val TOSHIAKI_POST_SUBJECT_MAX_CHARS = 100
internal const val TOSHIAKI_POST_COMMENT_MAX_CHARS = 10_000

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
internal class ToshiakiAttachmentWork {
    private var running by mutableIntStateOf(0)
    private var latestPick = 0

    val busy: Boolean get() = running > 0
    fun begin() { running++ }
    fun end() { if (running > 0) running-- }
    fun newPick(): Int = ++latestPick
    fun isLatest(pick: Int): Boolean = pick == latestPick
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("アップロードファイル")
                Text(fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextField(
                    value = comment,
                    onValueChange = { onCommentChange(fieldEdit(comment, it, TOSHIAKI_POST_COMMENT_MAX_CHARS)) },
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
    lastingScope: kotlinx.coroutines.CoroutineScope? = null,
    /** Tells a send's failure once this screen has gone (L157); the screen tells it itself while it is shown. */
    onLastingNotice: ((String) -> Unit)? = null,
    onBack: () -> Unit
) {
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

    fun replaceComment(
        text: String,
        selection: TextRange = TextRange(text.length),
        restoringDraft: Boolean = false
    ) {
        if (!restoringDraft) editedDraftFields.add(ToshiakiPostDraftField.COMMENT)
        val limitedText = text.cutText(TOSHIAKI_POST_COMMENT_MAX_CHARS)
        commentState.edit {
            replace(0, length, limitedText)
            this.selection = TextRange(
                selection.start.coerceIn(0, limitedText.length),
                selection.end.coerceIn(0, limitedText.length)
            )
        }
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
    val attachmentWork = remember(ownerKey) { ToshiakiAttachmentWork() }
    val postSending = remember(ownerKey) { ToshiakiPostSendState() }
    var sending by postSending.sendingState
    // The send itself is counted in LocalPostingInFlight (begin/end around it, also after the screen went, L157);
    // reporting `sending` as well counted one send twice.
    var message by postSending.messageState
    // Post failures stay until acknowledged (the transient notice below fades after 2.5 s).
    var postFailureMessage by postSending.postFailureMessageState

    fun launchScreenAction(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Job =
        scope.launchCompatScreenAction("CompatPost", { failure ->
            message = failure.toCompatUserMessage("操作に失敗しました")
        }, block)
    var pendingCompression by postSending.pendingCompressionState
    /** A video the board does not take, waiting for "あぷ小へ上げますか？" (aimg seq63), and the question. */
    var pendingVideoUps by postSending.pendingVideoUpsState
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
        if (isBuild) store.saveBuildDraft(draft.asBuildDraft(board.key)) else store.saveDraft(draft.copy(tabKey = tab.key))
    }

    suspend fun persistCurrentDraftOrDelete() {
        if (hasDraft()) {
            saveDraftRow(formDraft(Clock.System.now().toEpochMilliseconds()))
        } else {
            if (isBuild) store.deleteBuildDraft(board.key) else store.deleteDraft(tab.key)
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
    DisposableEffect(ownerKey) {
        onDispose {
            screenPresent[0] = false
            val pendingAttachment = attachmentSave[0]
            val pendingSend = postSend[0]
            lastingScope?.launch {
                runSuspendCatchingPreservingCancellation {
                    pendingAttachment?.join()
                    pendingSend?.join()
                    persistDraftOfThisForm()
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
            persistDraftOfThisForm()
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

    fun persistAcceptedAttachment(
        selected: SanitizedAttachment,
        pick: Int = attachmentWork.newPick(),
        onKept: (String) -> Unit = {},
    ) {
        // Gemini 12-07 r2 R2-M04: a choice made after this one is the attachment, whichever finishes first.
        if (!attachmentWork.isLatest(pick)) return
        val localFileSystem = fileSystem
        if (localFileSystem == null) {
            editedDraftFields.add(ToshiakiPostDraftField.ATTACHMENT)
            attachmentLocator = null
            attachment = selected
            return
        }
        attachmentWork.begin()
        // Kept on even when the screen closes meanwhile; the draft written then waits for it (L52).
        attachmentSave[0] = (lastingScope ?: scope).launchCompatScreenAction("CompatPost", { failure ->
            message = failure.toCompatUserMessage("操作に失敗しました")
        }) {
            try { persistCompatPostAttachment(localFileSystem, ownerKey, selected.image)
                .onSuccess { persistedLocator ->
                    if (!attachmentWork.isLatest(pick)) {
                        if (persistedLocator != attachmentLocator) {
                            deleteCompatPostAttachment(localFileSystem, persistedLocator, deleteContainer = true)
                        }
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
                }
                .onFailure { error ->
                    message = "添付ファイルを一時保存できませんでした: ${error.message.orEmpty()}"
                }
            } finally { attachmentWork.end() }
        }
    }

    // The あぷ小 pick has pickers of its own: a pick left without a choice left an "あぷ小 mode" behind, which then
    // took the next attachment, a shared image too, as an upload (L49).
    // Run within the pick's own read: picking again cancels this one, so an older picture never opens the dialog last.
    suspend fun acceptUpsAttachment(picked: ImageData) {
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

    fun acceptLocatedAttachment(selected: SanitizedAttachment, pick: Int = attachmentWork.newPick()) {
        val upsOffer = toshiakiVideoUpsOffer(selected.image, postingCapabilities.supportedExtensions,
            com.valoser.futacha.shared.site.boardSiteOf(board.originalUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE,
            attachmentAllowed = isBuild || postingCapabilities.replyAttachmentsAllowed)
        when (upsOffer) {
            is ToshiakiVideoUpsOffer.Offer -> { pendingVideoUps = selected to upsOffer.message; return }
            is ToshiakiVideoUpsOffer.Refuse -> { message = upsOffer.message; return }
            null -> Unit
        }
        if (!isBuild && !postingCapabilities.replyAttachmentsAllowed && !selected.isHandwriting) {
            message = "この板の返信は通常の添付に対応していません。お手書きはお絵描きから選択できます"
            return
        }
        val decision = decideCompatPostAttachment(
                attachment = selected.image,
                maxBytes = attachmentLimitBytes,
                supportedExtensions = postingCapabilities.supportedExtensions
            )
        when (decision) {
            ToshiakiPostAttachmentDecision.Accept -> persistAcceptedAttachment(selected, pick)
            ToshiakiPostAttachmentDecision.AskImageCompression -> {
                message = toshiakiPostAttachmentDecisionMessage(decision, selected.fileName, attachmentLimitBytes)
                pendingCompression = selected
            }
            ToshiakiPostAttachmentDecision.ConvertToJpeg -> {
                message = toshiakiPostAttachmentDecisionMessage(decision, selected.fileName, attachmentLimitBytes)
                attachmentWork.begin()
                launchScreenAction {
                    try {
                        SanitizedAttachment.metadataDropped(selected.image, attachmentLimitBytes, forceJpeg = true, stripGifMetadata = false)
                            .onSuccess { persistAcceptedAttachment(it, pick) }
                            .onFailure { message = "JPEGに変換できませんでした: ${it.message.orEmpty()}" }
                    } finally {
                        attachmentWork.end()
                    }
                }
            }
            else -> message = toshiakiPostAttachmentDecisionMessage(decision, selected.fileName, attachmentLimitBytes)
        }
    }

    /**
     * S-1 (owner 2026-12-06: 「位置情報は消そう」, invisibly): every picture or video attached here loses the place it was
     * taken, in place (same size, pixels and orientation), before it is decided on as before. The send waits meanwhile.
     */
    fun acceptAttachment(picked: ImageData) {
        val pick = attachmentWork.newPick()
        attachmentWork.begin()
        // Gemini 12-07 r2 R2-M02: a failure (a picture too large to go through in memory) is told and the picture left
        // out, not a crash. R2-M04: a picture chosen after this one is the attachment, whichever is ready first.
        launchScreenAction {
            val selected = try {
                SanitizedAttachment.locationOnly(picked).getOrThrow()
            } finally {
                attachmentWork.end()
            }
            if (attachmentWork.isLatest(pick)) acceptLocatedAttachment(selected, pick)
        }
    }

    val clipboardPaste = com.valoser.futacha.shared.ui.picker.rememberClipboardImagePaste(
        onImage = { acceptAttachment(it) }, onError = { message = it }
    )
    // The one check of "the form is at work" for every command (ToshiakiPostCommands) and the paste of the pickers.
    fun postBusy(): Boolean = sending || attachmentWork.busy || upsUploadInProgress || clipboardPaste.busy || openingHelp
    // Reset, discard and send start the form over: work asked for before (the network info) writes nothing into it,
    // and an attachment chosen before is not put back.
    val rounds = remember(ownerKey) { ToshiakiPostRounds() }
    fun startFormOver(): Int {
        rounds.startOver()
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
    val aimogeExtrasOwner = rememberAimogeExtrasOwner(attachment, ownerKey, board.originalUrl, matchContent = true)
    val launchMultiplePicker = com.valoser.futacha.shared.ui.board.rememberMultipleImagePickerLauncher(
        maxCount = toshiakiMultiPickMax(isAimogeBoard),
        maxBytes = POST_ATTACHMENT_MAX_BYTES,
        onSelectionError = { message = it },
        onImagesSelected = { picked, notice ->
            if (!upsUploadInProgress) {
                upsUploadInProgress = true
                launchScreenAction {
                    try {
                        val client = httpClient
                        // S-1: all of them lose their place first - the attachment, the あいもげ pictures, the あぷ小 ones.
                        // Design 2-2: once, here; the 2nd and 3rd and the あぷ小 ones go as they are, the first to acceptAttachment.
                        // Owner 2026-12-07: one at a time, each waiting in a temp file again (locateCompatPickedPictures).
                        val located = locateCompatPickedPictures(picked)
                        message = applyCompatPreparedPictures(
                            located, attachment, isBuild || postingCapabilities.replyAttachmentsAllowed, isAimogeBoard, board.originalUrl,
                            // Always taken: its location strip starts, and a failure is told then (G13).
                            setAttachment = { acceptAttachment(it); true },
                            upload = client?.let { c -> { image -> uploadCompatUps(c, image, "", storedDeleteKey, appVersion).getOrThrow() } },
                            appendName = { replaceComment(appendCompatPostText(commentState.text.toString(), it)) },
                            owner = aimogeExtrasOwner,
                            notice = notice
                        )
                    } finally {
                        upsUploadInProgress = false
                    }
                }
            } else picked.forEach(com.valoser.futacha.shared.util.PickedPicture::discard)
        }
    )

    val launchAttachmentPicker = rememberAttachmentPickerLauncher(
        // reference app uses ACTION_GET_CONTENT + CATEGORY_OPENABLE in both posting
        // modes and reuses the component selected by a toolbar long press.
        preference = AttachmentPickerPreference.COMPAT_REFERENCE_GET_CONTENT,
        mimeType = "*/*",
        maxBytes = POST_ATTACHMENT_MAX_BYTES,
        onImageSelected = { acceptAttachment(it) },
        onSelectionError = { message = it },
        onPasteImage = { pasteImage() }
    )
    val launchAttachmentChooser = rememberAttachmentPickerLauncher(
        preference = AttachmentPickerPreference.ALWAYS_ASK,
        mimeType = "*/*",
        maxBytes = POST_ATTACHMENT_MAX_BYTES,
        onImageSelected = { acceptAttachment(it) },
        onSelectionError = { message = it },
        onPasteImage = { pasteImage() }
    )
    val launchUpsPicker = rememberAttachmentPickerLauncher(
        preference = AttachmentPickerPreference.COMPAT_REFERENCE_GET_CONTENT,
        mimeType = "*/*",
        maxBytes = TOSHIAKI_UPS_PICKER_MAX_BYTES,
        onImageSelected = { acceptUpsAttachment(it) },
        onSelectionError = { message = it }
    )
    val launchUpsChooser = rememberAttachmentPickerLauncher(
        preference = AttachmentPickerPreference.ALWAYS_ASK,
        mimeType = "*/*",
        maxBytes = TOSHIAKI_UPS_PICKER_MAX_BYTES,
        onImageSelected = { acceptUpsAttachment(it) },
        onSelectionError = { message = it }
    )
    fun attachmentCommand(explicitChooser: Boolean = false) {
        if (attachment != null) {
            clearAttachment()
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
            lastingScope = lastingScope,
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
                    replaceComment(appendCompatPostText(commentState.text.toString(), info))
                }
            }
        },
        "model_info" to { replaceComment(appendCompatPostText(commentState.text.toString(), toshiakiPostDeviceInfo(appVersion))) },
        "reset" to {
            val pick = startFormOver()
            editedDraftFields.addAll(ToshiakiPostDraftField.entries)
            val resetFields = toshiakiPostResetFields(isBuild, deleteKey, initialDraft)
            name = resetFields.name
            email = resetFields.email
            subject = resetFields.subject
            replaceComment(resetFields.comment)
            deleteKey = resetFields.deleteKey
            val restored = if (isBuild) null else initialAttachment
            message = null
            when {
                restored == null -> clearAttachment()
                fileSystem == null -> { attachment = restored; attachmentLocator = initialAttachmentLocator }
                // Still the file the form was opened with: nothing to keep again.
                attachmentLocator != null && attachmentLocator == initialAttachmentLocator -> attachment = restored
                // The opening file may be gone (it went with the attachment that replaced it). Kept again from the
                // bytes, as a chosen attachment is: in the lasting scope the leaving draft waits for, and named by the
                // form only once the new file exists. Until then the form keeps the file it has.
                else -> persistAcceptedAttachment(restored, pick, onKept = { initialAttachmentLocator = it })
            }
        },
        "discard" to { if (hasDraft()) discardConfirm = true else leave() }
    )
    val launchSpeechRecognizer = rememberCompatSpeechRecognizer(
        onResult = { recognized -> replaceComment(appendCompatPostText(commentState.text.toString(), normalizeCompatSpeechResult(recognized))) },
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
                onDismissRequest = { pendingVideoUps = null },
                title = { Text(TOSHIAKI_VIDEO_UPS_TITLE) },
                text = { Text(question) },
                confirmButton = {
                    androidx.compose.material3.TextButton(modifier = Modifier.testTag("compat-video-ups-ok"), onClick = {
                        pendingVideoUps = null
                        if (!upsUploadInProgress) {
                            upsUploadInProgress = true
                            launchScreenAction {
                                try {
                                    val client = httpClient
                                    message = uploadCompatVideoToUps(video,
                                        client?.let { c -> { v -> uploadCompatUps(c, v, "", storedDeleteKey, appVersion).getOrThrow() } },
                                        appendName = { replaceComment(appendCompatPostText(commentState.text.toString(), it)) })
                                } finally {
                                    upsUploadInProgress = false
                                }
                            }
                        }
                    }) { Text("OK") }
                },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { pendingVideoUps = null }) { Text("キャンセル") } }
            )
        }
    }
    pendingCompression?.let { oversizedImage ->
        ToshiakiPostImageCompressConfirmation(
            onCompress = {
                pendingCompression = null
                // Compression can take seconds; sending meanwhile would post without the attachment.
                attachmentWork.begin()
                val pick = attachmentWork.newPick()
                launchScreenAction {
                    try {
                        SanitizedAttachment.metadataDropped(
                            oversizedImage.image,
                            attachmentLimitBytes,
                            stripGifMetadata = false
                        ).onSuccess {
                            // The save counts itself; this compression's count ends after it has begun.
                            persistAcceptedAttachment(it, pick)
                        }.onFailure { message = "画像を圧縮できませんでした: ${it.message.orEmpty()}" }
                    } finally {
                        attachmentWork.end()
                    }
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
                        launchScreenAction {
                            try {
                                uploadCompatUps(
                                    client = client,
                                    attachment = selected,
                                    comment = upsComment,
                                    deleteKey = upsDeleteKey,
                                    appVersion = appVersion
                                ).onSuccess { fileName ->
                                    replaceComment(appendCompatPostText(commentState.text.toString(), fileName))
                                    message = "${fileName}を追記しました"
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
                    name = ""; email = ""; subject = ""; replaceComment(""); deleteKey = ""
                    clearAttachment()
                    launchScreenAction {
                        // The draft goes first, then the files it named: never a saved draft naming a removed file.
                        if (isBuild) store.deleteBuildDraft(board.key) else store.deleteDraft(tab.key)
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
                TextButton(onClick = { sendConfirm = false; sendPost() }) { Text("送信する") }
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
