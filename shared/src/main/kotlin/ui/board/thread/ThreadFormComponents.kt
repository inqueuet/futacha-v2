package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import coil3.compose.rememberAsyncImagePainter
import kotlin.math.max
import com.valoser.futacha.shared.util.isVideoAttachmentName
import com.valoser.futacha.shared.ui.board.FutachaPostToolbar
import com.valoser.futacha.shared.ui.board.IncomingSharedAttachmentButton
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.ProvideThreadTextSizeTypography
import com.valoser.futacha.shared.ui.board.rememberAttachmentPickerLauncher
import com.valoser.futacha.shared.ui.board.rememberImeClauseHighlight
import com.valoser.futacha.shared.ui.board.rememberStableTextInputState
import com.valoser.futacha.shared.ui.board.rememberSyncedTextInput
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThreadFormDialog(
    title: String,
    subtitle: String?,
    barColorScheme: ColorScheme = MaterialTheme.colorScheme,
    attachmentPickerPreference: AttachmentPickerPreference,
    preferredFileManagerPackage: String?,
    emailPresets: List<String>,
    comment: String,
    onCommentChange: (String) -> Unit,
    name: String,
    onNameChange: (String) -> Unit,
    email: String,
    onEmailChange: (String) -> Unit,
    subject: String,
    onSubjectChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    /** The attachment this form processed (SanitizedAttachment step 5). */
    selectedImage: SanitizedAttachment?,
    onImageSelected: (SanitizedAttachment?) -> Unit,
    /**
     * A picture read back from the stored draft and not processed yet (design 4-2): taken while the form is open, its
     * place removed, then moved to [selectedImage] ([onPendingInputChange] null); shown as the attachment meanwhile.
     */
    pendingInput: ImageData?,
    onPendingInputChange: (ImageData?) -> Unit,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    isSubmitEnabled: Boolean,
    sendDescription: String,
    /**
     * Adding a picture (the shared one, the clipboard) does not wait for the subject or comment (re-audit L35: the shared
     * picture could not be attached or dropped until something was typed); false only while the post is being sent.
     */
    attachmentsEnabled: Boolean = true,
    showSubject: Boolean = true,
    showPassword: Boolean = true,
    bodyTextSize: ThreadBodyTextSize = ThreadBodyTextSize.Standard,
    boardUrl: String = "",
    isReply: Boolean = false,
    /** The form's name for its attachment's requests (PostFormWork). */
    formKey: String = futachaPostFormKey(isReply, boardUrl),
    /**
     * The very draft on the form: its board, and its thread for a reply ([futachaPostDraftKey]). A picture chosen before
     * the app ended is taken only by the draft it was chosen for ([formKey] is one for all the threads of a board).
     */
    draftKey: String,
) {
    val sharedFeatures = LocalFutachaSharedFeatures.current
    val commentLineCount = remember(comment) {
        if (comment.isBlank()) 0 else comment.count { it == '\n' } + 1
    }
    val commentByteCount = remember(comment) { utf8ByteLength(comment) }
    val scrollState = rememberScrollState()
    val textFieldColors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = MaterialTheme.colorScheme.primary,
        unfocusedIndicatorColor = MaterialTheme.colorScheme.outline
    )
    val commentInputState = rememberSyncedTextInput(comment, onCommentChange)
    val nameInputState = rememberSyncedTextInput(name, onNameChange)
    val emailInputState = rememberSyncedTextInput(email, onEmailChange)
    val subjectInputState = rememberSyncedTextInput(subject, onSubjectChange)
    val passwordInputState = rememberStableTextInputState(password, onPasswordChange)
    val scope = rememberCoroutineScope()
    // Every change of the attachment (and of the body by an あぷ小 upload) is asked for when the person acts and only the
    // newest one commits (PostFormWork): a slower earlier read or conversion never takes a newer choice's place.
    val work = com.valoser.futacha.shared.ui.picker.rememberPostFormWork(formKey, draft = draftKey)
    var attachmentProcessingError by remember { mutableStateOf<String?>(null) }
    val isSanitizingAttachment = work.isWorking
    var pendingCompression by remember { mutableStateOf<Pair<ImageData, FormRequest>?>(null) }
    /** A video the board does not take, waiting for "あぷ小へ上げますか？" (aimg seq63), and the question. */
    var pendingUps by remember { mutableStateOf<Pair<ImageData, String>?>(null) }
    /** The pick that asked the あぷ小 question: one replaced since is not answered (as the compression question). */
    var pendingUpsAskedBy by remember { mutableStateOf<FormRequest?>(null) }
    val postingCapabilities by produceState(com.valoser.futacha.shared.network.defaultBoardPostingCapabilities(boardUrl), boardUrl) {
        val repository = sharedFeatures?.repository
        if (repository != null && com.valoser.futacha.shared.site.canonicalizeBoardUrl(boardUrl) != null) {
            try { value = repository.getPostingCapabilities(boardUrl) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep the board's known fallback limits. */ }
        }
    }
    val currentPendingInput by androidx.compose.runtime.rememberUpdatedState(pendingInput)
    val latestPendingInputChange by androidx.compose.runtime.rememberUpdatedState(onPendingInputChange)
    val latestImageSelected by androidx.compose.runtime.rememberUpdatedState(onImageSelected)
    /**
     * Processes a picture for [request] and commits it only while [request] is still the newest change of the
     * attachment. [pending]: the restored picture this processing takes (design 4-2 (a)/(b)): taken, or dropped with the
     * picture on failure, unless another one came meanwhile. Without it the processing is a new pick, which replaces a
     * restored picture not taken yet (c). True when the picture is the attachment now.
     */
    suspend fun processFor(request: FormRequest, processing: FormProcessing, pending: ImageData? = null): Boolean {
        val result = processing.block()
        var taken = false
        val _ = work.commitNow(request) {
            val pendingStill = pending != null && currentPendingInput === pending
            if (pending != null && !pendingStill) return@commitNow
            result.onSuccess { taken = true; latestImageSelected(it) }
                .onFailure {
                    attachmentProcessingError = it.message ?: processing.failureMessage
                    // The picture already there is not left as the attachment the person replaced (and a restored one is
                    // not left as picked under a box shown on).
                    latestImageSelected(null)
                }
            if (currentPendingInput != null && (pendingStill || pending == null)) latestPendingInputChange(null)
        }
        return taken
    }
    /** Starts [processing] for [request] apart (a tap that cannot wait); counted in [isSanitizingAttachment]. */
    fun startProcessing(request: FormRequest, processing: FormProcessing, pending: ImageData? = null) {
        val _ = work.start(scope, request) { val _ = processFor(request, processing, pending) }
    }
    var videoUploadInProgress by remember { mutableStateOf(false) }
    com.valoser.futacha.shared.ui.ReportPostingInFlight(videoUploadInProgress)
    fun clearForm() {
        if (videoUploadInProgress) return
        // The reset is the newest change of the attachment and of the body: work asked for before writes nothing back.
        val _ = work.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
        val _ = work.commitNow(work.ask()) { onClear() }
    }
    // A close while a video goes up to あぷ小 waits for it, and says so (before, close, キャンセル and Back did nothing).
    val dismissAfterUpload = {
        if (!videoUploadInProgress) onDismiss() else attachmentProcessingError = FUTACHA_CLOSE_WAITS_FOR_VIDEO_UPLOAD
    }
    fun removeAttachment() {
        val _ = work.commitNow(work.ask()) {
            if (currentPendingInput != null) latestPendingInputChange(null)
            latestImageSelected(null)
        }
    }
    fun processingOf(image: ImageData): FormProcessing {
        // SanitizedAttachment step 3 (owner 2026-12-07, N1): every attachment loses its place; the switch is gone.
        // SanitizedAttachment step 2 (N3): handwriting is checked too (the app's own drawing comes back as it is).
        if (image.isHandwriting) {
            return FormProcessing("画像の位置情報を削除できませんでした") {
                SanitizedAttachment.locationOnly(image)
            }
        }
        if (image.fileName.isVideoAttachmentName()) {
            // S-2: a video loses its location boxes without re-encoding (MP4/MOV/M4V/3GP; WebM as it is); a picture
            // named like a video loses its GPS in place (step 2, 7a).
            return FormProcessing("画像の位置情報を削除できませんでした") {
                SanitizedAttachment.video(image)
            }
        }
        return FormProcessing("画像の位置情報を削除できませんでした") {
            SanitizedAttachment.metadataDropped(
                image = image,
                maxBytes = max(image.bytes.size, 8 * 1024 * 1024),
                stripGifMetadata = true
            )
        }
    }
    // Gemini 12-07 M-07: a form opened with an attachment it did not process (a draft's) sent the picture with its place.
    // SanitizedAttachment step 5 (design 4-2): such a picture now waits as [pendingInput], watched for as long as the
    // form is open (a slow draft read may bring it after the form opened); each one loses its place and becomes the
    // attachment, or goes on failure (R2-M05: a picture that cannot be redrawn is taken off, as before). What the form
    // processed itself is never processed again here (design 4-1). As any processing, the send waits for it. A change
    // under way (a pick being read or processed) is the newer choice: the restored picture waits, and is taken only if
    // that change committed nothing over it.
    // The watch outlives the composition it started in: a restored picture is processed by the newest form's step.
    val latestStartProcessing by rememberUpdatedState { request: FormRequest, processing: FormProcessing, pending: ImageData? ->
        startProcessing(request, processing, pending)
    }
    androidx.compose.runtime.LaunchedEffect(work) {
        androidx.compose.runtime.snapshotFlow { currentPendingInput to work.isWorking }.collect { (input, working) ->
            if (input == null || working) return@collect
            latestStartProcessing(work.askForTheForm(), FormProcessing("画像の位置情報を削除できませんでした") {
                SanitizedAttachment.locationOnly(input)
            }, input)
        }
    }
    /**
     * The board's decision on a picked picture: how to process it, or null when it is refused or a question is asked
     * first (G13; the question carries [request] and is answered as its own change).
     */
    fun decide(image: ImageData, request: FormRequest): FormProcessing? {
        // A new pick replaces what was there however it ends: its question replaces an earlier one, and a pick that ends
        // in a question or a refusal takes the earlier picture off, as one whose processing fails does (a send went with
        // the picture the person had replaced).
        pendingUps = null
        pendingUpsAskedBy = null
        pendingCompression = null
        fun takeOffEarlier() {
            val _ = work.commitNow(request) {
                if (currentPendingInput != null) latestPendingInputChange(null)
                latestImageSelected(null)
            }
        }
        val isAimoge = com.valoser.futacha.shared.site.boardSiteOf(boardUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE
        val attachmentAllowed = !isReply || postingCapabilities.replyAttachmentsAllowed
        when (val ups = com.valoser.futacha.shared.ui.toshiaki.toshiakiVideoUpsOffer(image, postingCapabilities.supportedExtensions, isAimoge, attachmentAllowed)) {
            is com.valoser.futacha.shared.ui.toshiaki.ToshiakiVideoUpsOffer.Offer -> {
                takeOffEarlier(); attachmentProcessingError = null; pendingUps = image to ups.message; pendingUpsAskedBy = request; return null
            }
            is com.valoser.futacha.shared.ui.toshiaki.ToshiakiVideoUpsOffer.Refuse -> { takeOffEarlier(); attachmentProcessingError = ups.message; return null }
            null -> Unit
        }
        if (isReply && !postingCapabilities.replyAttachmentsAllowed && !image.isHandwriting) {
            takeOffEarlier()
            attachmentProcessingError = "この板の返信は通常の添付に対応していません。お手書きはお絵描きから選択できます"
            return null
        }
        attachmentProcessingError = null
        // Files above the old 8 MB picker cap always go through the size decision.
        // (A format the board does not take, such as WebP on img, always goes through the decision to be converted.)
        if (sharedFeatures == null && image.bytes.size <= com.valoser.futacha.shared.util.MAX_PICKED_IMAGE_BYTES &&
            com.valoser.futacha.shared.ui.toshiaki.toshiakiPostAttachmentExtension(image.fileName) in postingCapabilities.supportedExtensions.map(String::lowercase)
        ) {
            return processingOf(image)
        }
        val limit = postingCapabilities.maxFileSizeBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val decision = com.valoser.futacha.shared.ui.toshiaki.decideCompatPostAttachment(image, limit, postingCapabilities.supportedExtensions)
        return when (decision) {
            com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostAttachmentDecision.Accept -> processingOf(image)
            com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostAttachmentDecision.AskImageCompression -> { takeOffEarlier(); pendingCompression = image to request; null }
            com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostAttachmentDecision.ConvertToJpeg -> FormProcessing("JPEGに変換できませんでした") {
                SanitizedAttachment.metadataDropped(image, limit, forceJpeg = true, stripGifMetadata = false)
            }
            else -> {
                takeOffEarlier()
                attachmentProcessingError = com.valoser.futacha.shared.ui.toshiaki.toshiakiPostAttachmentDecisionMessage(decision, image.fileName, limit)
                null
            }
        }
    }
    /** Takes a picked picture inside its own change: true only once it is the attachment (refused, failed, asked: false). */
    suspend fun takePicked(image: ImageData, request: FormRequest): Boolean {
        if (!work.isLatest(request)) return false
        val processing = decide(image, request) ?: return false
        return processFor(request, processing)
    }
    /** A picture handed over by a tap (the shared one, a drawing): its change is asked now. True when it is being taken. */
    fun acceptNow(image: ImageData): Boolean {
        val request = work.ask()
        val processing = decide(image, request) ?: return false
        startProcessing(request, processing)
        return true
    }
    val latestComment by androidx.compose.runtime.rememberUpdatedState(comment)
    val latestCommentChange by androidx.compose.runtime.rememberUpdatedState(onCommentChange)
    pendingUps?.let { (video, question) -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { pendingUps = null; pendingUpsAskedBy = null },
        title = { Text(com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_VIDEO_UPS_TITLE) }, text = { Text(question) },
        confirmButton = { TextButton(modifier = Modifier.testTag("futacha-video-ups-ok"), onClick = {
            if (videoUploadInProgress) return@TextButton
            pendingUps = null
            val asked = pendingUpsAskedBy
            pendingUpsAskedBy = null
            // Only the video the newest pick asked about goes up.
            if (asked == null || !work.isLatest(asked)) return@TextButton
            val features = sharedFeatures
            val client = features?.httpClient
            // The delete key the form shows, never another mode's remembered one.
            val key = password
            val request = work.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
            val job = work.start(scope, request) {
                // S-2: the video goes up without its location boxes.
                val sent = SanitizedAttachment.video(video).getOrElse {
                    attachmentProcessingError = "画像の位置情報を削除できませんでした"
                    return@start
                }
                attachmentProcessingError = com.valoser.futacha.shared.ui.toshiaki.uploadCompatVideoToUps(sent,
                    client?.let { c -> { v -> com.valoser.futacha.shared.ui.toshiaki.uploadCompatUps(c, v, "", key, features.appVersion).getOrThrow() } },
                    // A form reset since the upload began keeps its empty body: the name is told instead (the message
                    // the upload answers; set here before, it was replaced by the upload's own at once).
                    appendName = { name ->
                        work.commitNow(request) { latestCommentChange(com.valoser.futacha.shared.ui.toshiaki.appendCompatPostText(latestComment, name)) }
                    })
            }
            if (job != null) {
                videoUploadInProgress = true
                job.invokeOnCompletion { videoUploadInProgress = false }
            }
        }) { Text("OK") } }, dismissButton = { TextButton(onClick = { pendingUps = null; pendingUpsAskedBy = null }) { Text("キャンセル") } }) } }
    pendingCompression?.let { (image, asked) -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { pendingCompression = null },
        title = { Text("画像を圧縮しますか？") }, text = { Text("この板の添付上限を超えています。上限に収まるよう圧縮します。") },
        confirmButton = { TextButton(onClick = {
            pendingCompression = null
            // The question belongs to the pick that asked it: one replaced since (another pick, a removal) is not answered.
            if (!work.isLatest(asked)) return@TextButton
            startProcessing(work.ask(), FormProcessing("圧縮できませんでした") {
                SanitizedAttachment.metadataDropped(image, postingCapabilities.maxFileSizeBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), stripGifMetadata = false)
            })
        }) { Text("圧縮") } }, dismissButton = { TextButton(onClick = { pendingCompression = null }) { Text("キャンセル") } }) } }
    // Read up to the compat picker limit (32 MB) so a large photo reaches the
    // compression dialog below instead of failing to load at 8 MB (K2).
    fun chooseNormalAttachment(launcher: () -> Unit) {
        if (isReply && !postingCapabilities.replyAttachmentsAllowed) {
            attachmentProcessingError = "この板の返信は通常の添付に対応していません。お手書きはお絵描きから選択できます"
        } else launcher()
    }
    val imagePickerLauncher = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = work,
        preference = attachmentPickerPreference,
        maxBytes = com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES,
        preferredFileManagerPackage = preferredFileManagerPackage,
        onSelectionError = { attachmentProcessingError = it },
        onImageSelected = { image, request -> val _ = takePicked(image, request) }
    )
    val videoPickerLauncher = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = work,
        preference = attachmentPickerPreference,
        mimeType = "video/*",
        maxBytes = com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES,
        preferredFileManagerPackage = preferredFileManagerPackage,
        onSelectionError = { attachmentProcessingError = it },
        onImageSelected = { image, request -> val _ = takePicked(image, request) }
    )
    val clipboardPaste = com.valoser.futacha.shared.ui.picker.rememberPostClipboardPaste(
        work = work,
        onImage = { image, request -> val _ = takePicked(image, request) }, onError = { attachmentProcessingError = it }
    )
    /** The send, only with nothing under way: a send pressed while a picture is still prepared waits for it. */
    fun submitIfReady() {
        if (videoUploadInProgress) return
        if (work.isWorking) { attachmentProcessingError = com.valoser.futacha.shared.ui.picker.POST_FORM_STILL_WORKING; return }
        onSubmit()
    }
    var overflowMenuExpanded by remember { mutableStateOf(false) }

    FutachaAppLockAwareWindow { Dialog(
        onDismissRequest = dismissAfterUpload,
        properties = threadFormDialogProperties()
    ) {
        ThreadFormDialogSoftInputMode()
        ProvideThreadTextSizeTypography(bodyTextSize) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (threadFormPadsSystemBars) Modifier.navigationBarsPadding() else Modifier)
                    .imePadding()
                    .testTag("thread-form-content")
            ) {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            subtitle?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            dismissAfterUpload()
                        }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "閉じる"
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            overflowMenuExpanded = true
                        }) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = "その他"
                            )
                        }
                        DropdownMenu(
                            expanded = overflowMenuExpanded,
                            onDismissRequest = { overflowMenuExpanded = false }
                        ) {
                            DropdownMenuItem(text = { Text("画像を貼り付け") },
                                enabled = !clipboardPaste.busy && !isSanitizingAttachment,
                                onClick = { overflowMenuExpanded = false; chooseNormalAttachment(clipboardPaste.paste) })
                            DropdownMenuItem(
                                text = { Text("キャンセル") },
                                onClick = {
                                    overflowMenuExpanded = false
                                    dismissAfterUpload()
                                }
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = barColorScheme.primary,
                        titleContentColor = barColorScheme.onPrimary,
                        navigationIconContentColor = barColorScheme.onPrimary,
                        actionIconContentColor = barColorScheme.onPrimary
                    )
                )
                HorizontalDivider()
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(scrollState)
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        TextField(
                            state = commentInputState.state,
                            inputTransformation = commentInputState.inputTransformation,
                            outputTransformation = rememberImeClauseHighlight(commentInputState.state),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusProperties {
                                    up = FocusRequester.Cancel
                                    down = FocusRequester.Cancel
                                    left = FocusRequester.Cancel
                                    right = FocusRequester.Cancel
                                },
                            label = { Text("コメント") },
                            lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.MultiLine(2, 5),
                            textStyle = MaterialTheme.typography.bodyLarge,
                            colors = textFieldColors,
                            trailingIcon = {
                                if (comment.isNotBlank()) {
                                    IconButton(onClick = {
                                        onCommentChange("")
                                    }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "コメントをクリア"
                                        )
                                    }
                                }
                            },
                            keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Default),
                            // Next and Previous do nothing here (the comment keeps the focus), as KeyboardActions(onNext = {}, onPrevious = {})
                            // did; the Enter key of this multi-line field adds a line and is not an action.
                            onKeyboardAction = {}
                        )
                        Text(
                            text = "${commentLineCount}行 ${commentByteCount}バイト",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (postingCapabilities.nameAllowed) TextField(
                        state = nameInputState.state,
                        inputTransformation = nameInputState.inputTransformation,
                        outputTransformation = rememberImeClauseHighlight(nameInputState.state),
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("おなまえ") },
                        lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                        textStyle = MaterialTheme.typography.bodyLarge,
                        colors = textFieldColors,
                        keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Next)
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextField(
                            state = emailInputState.state,
                            inputTransformation = emailInputState.inputTransformation,
                            outputTransformation = rememberImeClauseHighlight(emailInputState.state),
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("メール") },
                            lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                            textStyle = MaterialTheme.typography.bodyLarge,
                            colors = textFieldColors,
                            keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Next)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            emailPresets.forEachIndexed { index, preset ->
                                Text(
                                    text = preset,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable {
                                            onEmailChange(preset)
                                        }
                                        .padding(start = if (index == 0) 0.dp else 8.dp)
                                )
                            }
                        }
                    }

                    if (showSubject && postingCapabilities.subjectAllowed) {
                        TextField(
                            state = subjectInputState.state,
                            inputTransformation = subjectInputState.inputTransformation,
                            outputTransformation = rememberImeClauseHighlight(subjectInputState.state),
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("題名") },
                            lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                            textStyle = MaterialTheme.typography.bodyLarge,
                            colors = textFieldColors,
                            keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Next)
                        )
                    }

                    if (showPassword) {
                        TextField(
                            value = passwordInputState.value,
                            onValueChange = { nextValue ->
                                passwordInputState.onValueChange(nextValue)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("削除キー") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge,
                            visualTransformation = PasswordVisualTransformation(),
                            supportingText = {
                                Text("削除用. 英数字で8字以内", style = MaterialTheme.typography.bodySmall)
                            },
                            colors = textFieldColors,
                            keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Done)
                        )
                    }

                    // Design 4-2: the restored picture not taken yet is shown as the attachment meanwhile.
                    (pendingInput ?: selectedImage?.image)?.let { image ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(100.dp)
                                        .testTag("thread-form-attachment-preview")
                                        .clip(MaterialTheme.shapes.small)
                                        .background(MaterialTheme.colorScheme.surface),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (image.fileName.isVideoAttachmentName()) {
                                        Icon(
                                            imageVector = Icons.Rounded.VideoLibrary,
                                            contentDescription = "選択した動画",
                                            modifier = Modifier.size(42.dp)
                                        )
                                    } else {
                                        androidx.compose.foundation.Image(
                                            painter = rememberAsyncImagePainter(
                                                com.valoser.futacha.shared.ui.image.rememberImageRequestWithin(image.bytes, 100.dp, crop = true),
                                                imageLoader = com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader.current
                                            ),
                                            contentDescription = "選択した画像のプレビュー",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = image.fileName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${image.bytes.size / 1024} KB",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = {
                                    removeAttachment()
                                }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = "添付を削除"
                                    )
                                }
                            }
                        }
                    }
                    attachmentProcessingError?.let { message ->
                        Text(
                            text = message,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                IncomingSharedAttachmentButton(enabled = attachmentsEnabled && !isSanitizingAttachment,
                    onAttach = { acceptNow(it) })
                HorizontalDivider()
                Surface(
                    color = barColorScheme.surfaceVariant,
                    contentColor = barColorScheme.onSurfaceVariant
                ) {
                    if (sharedFeatures != null) {
                        FutachaPostToolbar(
                            features = sharedFeatures, boardUrl = boardUrl, comment = comment,
                            onCommentChange = onCommentChange, password = password,
                            work = work,
                            takePicture = { image, request -> takePicked(image, request) },
                            onDrawingSaved = { drawing ->
                                if (work.takeNow(scope) { request -> takePicked(drawing, request) }) com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved.Attached
                                else com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved.NotAttached(attachmentProcessingError)
                            }, onChooseImage = { chooseNormalAttachment(imagePickerLauncher) },
                            onChooseVideo = { chooseNormalAttachment(videoPickerLauncher) },
                            onPasteImage = { chooseNormalAttachment(clipboardPaste.paste) }, onSubmit = { submitIfReady() },
                            onClear = { clearForm() }, onDismiss = dismissAfterUpload,
                            enabled = attachmentsEnabled && !isSanitizingAttachment && !clipboardPaste.busy && !videoUploadInProgress,
                            attachmentEnabled = !isSanitizingAttachment && !clipboardPaste.busy,
                            attachmentPickerPreference = attachmentPickerPreference,
                            preferredFileManagerPackage = preferredFileManagerPackage,
                            currentAttachment = selectedImage,
                            attachmentAllowed = !isReply || postingCapabilities.replyAttachmentsAllowed,
                            // P12-12: the 2nd and 3rd あいもげ pictures lose their place as the first one does.
                            prepareExtra = { image -> SanitizedAttachment.picked(image) },
                            aimogeFormKey = isReply,
                            draftKey = draftKey,
                        )
                    } else Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 4.dp)
                            .navigationBarsPadding(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(
                            onClick = {
                                submitIfReady()
                            },
                            enabled = attachmentsEnabled && !isSanitizingAttachment && !clipboardPaste.busy && !videoUploadInProgress
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = sendDescription,
                                tint = LocalContentColor.current
                            )
                        }
                        IconButton(onClick = {
                            chooseNormalAttachment(imagePickerLauncher)
                        }) {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = "画像を選択",
                                tint = LocalContentColor.current
                            )
                        }
                        IconButton(onClick = {
                            chooseNormalAttachment(videoPickerLauncher)
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.VideoLibrary,
                                contentDescription = "動画を選択",
                                tint = LocalContentColor.current
                            )
                        }
                        IconButton(onClick = {
                            clearForm()
                        }, enabled = !videoUploadInProgress) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "入力をクリア",
                                tint = LocalContentColor.current
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            dismissAfterUpload()
                        }) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = "その他",
                                tint = LocalContentColor.current
                            )
                        }
                    }
                }
            }
        }
        }
    } }
}

private fun utf8ByteLength(value: String): Int {
    var total = 0
    var index = 0
    while (index < value.length) {
        val code = value[index].code
        val nextCode = value.getOrNull(index + 1)?.code
        val hasSurrogatePair =
            code in 0xD800..0xDBFF &&
                nextCode != null &&
                nextCode in 0xDC00..0xDFFF
        total += when {
            code <= 0x7F -> 1
            code <= 0x7FF -> 2
            hasSurrogatePair -> {
                index += 1
                4
            }
            else -> 3
        }
        index += 1
    }
    return total
}

private typealias FormRequest = com.valoser.futacha.shared.util.ChangeRequest<com.valoser.futacha.shared.ui.picker.PostFormSlot>

/** How a picked picture is made ready: [block], and what is told (and whether the attachment goes) when it fails. */
/**
 * The processing of a picked picture. A failure always takes the earlier picture off, as a refusal or a question does:
 * the person chose to replace it, and a send went with the picture they had replaced.
 */
private class FormProcessing(
    val failureMessage: String,
    val block: suspend () -> Result<SanitizedAttachment>,
)

/** Told when the form is closed while a video goes up to あぷ小: the close waits for the upload. */
internal const val FUTACHA_CLOSE_WAITS_FOR_VIDEO_UPLOAD = "動画をあぷ小へ上げています。終わってから閉じてください"

/** The very draft on a futacha form: a new thread's is its board's ([threadId] null), a reply's its thread's. */
internal fun futachaPostDraftKey(boardUrl: String, threadId: String?): String = if (threadId == null) "new:$boardUrl" else "reply:$boardUrl:$threadId"

/** The draft a futacha form edits, by which its attachment's requests and changes are counted (PostFormWork). */
internal fun futachaPostFormKey(isReply: Boolean, boardUrl: String): String = "futacha:${if (isReply) "reply" else "new"}:$boardUrl"
