package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.util.ToolbarOverflowHints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.toshiaki.*
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Clock

@Composable
internal fun FutachaPostToolbar(
    features: FutachaSharedFeatures,
    boardUrl: String,
    comment: String,
    onCommentChange: (String) -> Unit,
    password: String,
    /** The form's attachment work: the several-picture and あぷ小 picks ask their changes through it (PostFormWork). */
    work: com.valoser.futacha.shared.ui.picker.PostFormWork,
    /**
     * Takes the first picture of a several-picture pick inside the pick's change: true only once it is the attachment
     * (refused, failed, or a question asked first: false).
     */
    takePicture: suspend (ImageData, com.valoser.futacha.shared.util.ChangeRequest<com.valoser.futacha.shared.ui.picker.PostFormSlot>) -> Boolean,
    /** A saved drawing, handed to the form as a new change of the attachment. */
    onDrawingSaved: suspend (ImageData) -> com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved,
    onChooseImage: () -> Unit,
    onChooseVideo: () -> Unit,
    onPasteImage: () -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean,
    // False while the form is still stripping/compressing the previous attachment (U-4).
    attachmentEnabled: Boolean = true,
    attachmentPickerPreference: com.valoser.futacha.shared.util.AttachmentPickerPreference,
    preferredFileManagerPackage: String?,
    /** The form's attachment now, so a multiple pick knows whether its first picture becomes it. */
    currentAttachment: SanitizedAttachment? = null,
    /** False on a reply that takes no normal attachment (img): every picked picture then goes to あぷ小. */
    attachmentAllowed: Boolean = true,
    /**
     * P12-12 / C-2: the location/EXIF removal for the 2nd picture onward of a multiple pick (the あいもげ extras and the
     * あぷ小 uploads) and for the あぷ小 pick (SanitizedAttachment step 5: always given; design 3).
     */
    prepareExtra: suspend (ImageData) -> Result<SanitizedAttachment> = { SanitizedAttachment.picked(it) },
    /** Which form of the board this is (reply or new thread): a closed form's あいもげ pictures come back only to it. */
    aimogeFormKey: Any? = null,
    /** The very draft on the form ([com.valoser.futacha.shared.ui.board.thread.futachaPostDraftKey]): what its あいもげ pictures are kept under. */
    draftKey: String,
) {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val scope = rememberCoroutineScope()
    val latestComment by rememberUpdatedState(comment)
    // Every あぷ小 upload carries the delete key the form shows now, never another mode's remembered one.
    val latestPassword by rememberUpdatedState(password)
    val master = remember { futachaPostToolbarMaster() }
    var toolbar by remember { mutableStateOf(master.mapIndexed { index, item -> ClassicToolbarItem(item.key, index, item.defaultActive) }) }
    var editing by remember { mutableStateOf(false) }
    var drawing by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    var attachmentMenu by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    // Whether this toolbar is still on screen, for a late result (L39).
    val shown = remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { shown.value = false } }
    var busy by remember { mutableStateOf(false) }
    com.valoser.futacha.shared.ui.ReportPostingInFlight(busy)
    var sendConfirmation by remember { mutableStateOf<Pair<String, com.valoser.futacha.shared.ui.picker.PostFormConfirmation>?>(null) }
    var upsAttachment by remember { mutableStateOf<SanitizedAttachment?>(null) }
    var upsComment by remember { mutableStateOf("") }
    var upsDeleteKey by remember { mutableStateOf(password) }
    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = failure.message ?: "操作に失敗しました" }
            finally { busy = false }
        }
    }
    LaunchedEffect(features.store, editing) {
        if (!editing) {
            try { toolbar = features.store.loadToolbar(ClassicToolbarSurface.POST) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message = "ツールバーを読み込めませんでした" }
        }
    }
    val speech = rememberCompatSpeechRecognizer(
        onResult = { onCommentChange(appendCompatPostText(latestComment, normalizeCompatSpeechResult(it))) },
        onError = { message = it }
    )
    val pickUps = rememberPostAttachmentPickerLauncher(
        work = work,
        piece = com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD,
        preference = attachmentPickerPreference,
        maxBytes = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_PICKER_MAX_BYTES,
        preferredFileManagerPackage = preferredFileManagerPackage,
        onSelectionError = { message = it },
        // Within the pick's own change: picking again cancels this preparation, so an older picture never lands last.
        onImageSelected = { picked, request ->
            // S-1: the picture for あぷ小 loses its place as the attachment does.
            when (val pick = com.valoser.futacha.shared.ui.toshiaki.prepareCompatUpsPick(picked, prepareExtra)) {
                com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.StripFailed -> message = "画像の位置情報を削除できませんでした"
                com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.TooLarge -> message = "あぷ小は3000KBまでです"
                is com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.Ready -> {
                    val prepared = pick.prepared
                    val _ = work.commitNow(request) {
                        if (prepared.shrunk) message = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_SHRUNK_NOTICE
                        upsComment = ""
                        upsDeleteKey = latestPassword
                        upsAttachment = prepared.image
                    }
                }
            }
        }
    )
    val isAimogeBoard = remember(boardUrl) { com.valoser.futacha.shared.site.boardSiteOf(boardUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE }
    val latestAttachment by rememberUpdatedState(currentAttachment)
    val aimogeExtrasOwner = com.valoser.futacha.shared.ui.toshiaki.rememberAimogeExtrasOwner(
        currentAttachment, boardUrl, aimogeFormKey,
        kept = com.valoser.futacha.shared.ui.toshiaki.rememberAimogeExtrasKeptIn(features.fileSystem, boardUrl, "futacha:$draftKey")
    ) { message = it }
    // SanitizedAttachment step 3 (owner 2026-12-07, N1/N8): the form's 「位置情報・EXIFを削除」 switch is gone, so the
    // effects that processed the held あいもげ pictures again when it was turned on (M-07, R2-H1) are gone too: every
    // picture is picked through [prepareExtra], which always removes the place.
    val pickMany = com.valoser.futacha.shared.ui.board.rememberMultipleImagePickerLauncher(
        maxCount = com.valoser.futacha.shared.ui.toshiaki.toshiakiMultiPickMax(isAimogeBoard),
        maxBytes = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_PICKER_MAX_BYTES,
        work = work,
        restGoWithTheFirst = isAimogeBoard,
        firstIsTheAttachment = { latestAttachment == null && attachmentAllowed },
        onSelectionError = { message = it },
        // Runs as the pick's change, asked for as the picker opened: a picture attached, shared or removed since
        // dropped it, so where the pictures go is decided by the form as it was then.
        onImagesSelected = { picked, notice, request ->
            // A pick that arrives while another tool runs is dropped, as before; its temp files go with it.
            if (busy) {
                withContext(Dispatchers.IO) { picked.forEach(com.valoser.futacha.shared.util.PickedPicture::discard) }
                return@rememberMultipleImagePickerLauncher
            }
            busy = true
            try {
                val client = features.httpClient
                val key = latestPassword
                val told = com.valoser.futacha.shared.ui.toshiaki.applyCompatPickedPictures(
                    picked, latestAttachment, attachmentAllowed, isAimogeBoard, boardUrl,
                    setAttachment = { image -> takePicture(image, request) },
                    upload = client?.takeUnless { request.fromEndedProcess }?.let { c -> { image -> uploadCompatUps(c, image, "", key, features.appVersion).getOrThrow() } },
                    // Through the pick's own change: a form cleared since keeps its empty body, and the names that went up
                    // (the pictures are on あぷ小 already) are told instead.
                    appendName = { name -> work.commitNow(request) { onCommentChange(appendCompatPostText(latestComment, name)) } },
                    isLatest = { work.isLatest(request) },
                    owner = aimogeExtrasOwner,
                    prepareExtra = prepareExtra,
                    // C-2: the pictures going to あぷ小 lose their place the same way.
                    prepareUpload = prepareExtra,
                    notice = notice
                ).ifEmpty { null }
                if (told != null) message = told
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = failure.message ?: "操作に失敗しました"
            } finally {
                busy = false
            }
        }
    )
    fun commandEnabled(key: String): Boolean = when (key) {
        "send" -> enabled
        "attach", "pallete", "reset" -> attachmentEnabled
        else -> true
    }
    fun runCommand(key: String) {
        overflow = false
        when (key) {
            "send" -> {
                if (!enabled || busy) return
                val warning = toshiakiPostDestinationWarning(boardUrl, comment,
                    features.value("control", "controlPostDestinationConfirm", "板名の誤投稿確認") == "ON")
                if (warning != null || features.value("control", "controlPostConfirm", "送信時の確認") != "OFF") {
                    // What the person confirms is the form as it is now: a change since does not go with this confirmation.
                    sendConfirmation = (warning ?: "この内容を送信しますか？") to work.confirmation()
                } else onSubmit()
            }
            "attach" -> if (attachmentEnabled) attachmentMenu = true
            "pallete" -> if (attachmentEnabled) drawing = true
            "sio" -> pickUps()
            "voice_input" -> speech()
            "network_info" -> perform {
                val info = fetchCompatPostNetworkInfo(features.httpClient, "Futacha/${features.appVersion}")
                onCommentChange(appendCompatPostText(latestComment, info))
            }
            "model_info" -> onCommentChange(appendCompatPostText(comment,
                toshiakiPostDeviceInfo(features.appVersion).replace("ふたば＠アプリ としあき(仮)", "ふたちゃ")))
            "reset" -> onClear()
            "discard" -> onDismiss()
        }
    }
    val toolbarScroll = rememberScrollState()
    // The shared edge hints show that more commands (and "投稿のその他") are off screen (L150).
    Box(Modifier.fillMaxWidth().navigationBarsPadding()) {
    Row(Modifier.fillMaxWidth().horizontalScroll(toolbarScroll),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        remember(toolbar) { toolbar.filter { it.active }.sortedBy { it.position } }.forEach { item ->
            IconButton(enabled = !busy && commandEnabled(item.key), onClick = { runCommand(item.key) }) {
                Icon(toshiakiToolbarIcon(item.key), master.firstOrNull { it.key == item.key }?.label ?: item.key)
            }
        }
        Box {
            IconButton(onClick = { overflow = true }, enabled = !busy) { Icon(Icons.Default.MoreVert, "投稿のその他") }
            DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                remember(toolbar) { toolbar.filterNot { it.active }.sortedBy { it.position } }.forEach { item ->
                    DropdownMenuItem(text = { Text(master.firstOrNull { it.key == item.key }?.label ?: item.key) },
                        enabled = commandEnabled(item.key), onClick = { runCommand(item.key) })
                }
                DropdownMenuItem(text = { Text("画像を貼り付け") }, enabled = attachmentEnabled, onClick = { overflow = false; onPasteImage() })
                DropdownMenuItem(text = { Text("ツールバー編集") }, onClick = { overflow = false; editing = true })
                DropdownMenuItem(text = { Text("送信・操作の設定") }, onClick = { overflow = false; features.openSettings("control") })
            }
            DropdownMenu(expanded = attachmentMenu, onDismissRequest = { attachmentMenu = false }) {
                DropdownMenuItem(text = { Text("画像を選択") }, onClick = { attachmentMenu = false; onChooseImage() })
                DropdownMenuItem(text = { Text("画像を貼り付け") }, enabled = attachmentEnabled, onClick = { attachmentMenu = false; onPasteImage() })
                DropdownMenuItem(text = { Text("動画を選択") }, onClick = { attachmentMenu = false; onChooseVideo() })
                pickMany?.let { launch ->
                    DropdownMenuItem(text = { Text(com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_MULTI_PICK_LABEL) },
                        onClick = { attachmentMenu = false; launch() })
                }
            }
        }
    }
    ToolbarOverflowHints(toolbarScroll)
    }
    if (editing || drawing) FutachaAppLockAwareWindow {
        Dialog(onDismissRequest = { if (!drawing) editing = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                if (editing) ToshiakiToolbarEditorScreen(ClassicToolbarSurface.POST, features.store, onBack = { editing = false },
                    master = futachaPostToolbarMaster())
                else ToshiakiPostDrawingScreen(onSaved = { image ->
                    val saved = onDrawingSaved(image)
                    if (saved is com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved.NotAttached) return@ToshiakiPostDrawingScreen saved
                    drawing = false
                    // The person's copy is written afterwards and outlives the post form (L39); a failure is told here while
                    // the toolbar is shown, else as the mode's notice.
                    features.fileSystem?.let { fs ->
                        launchCompatDrawingCopy(features.lastingScope ?: compositionLastingWork, fs,
                            parseCompatSaveLocation(features.value("storage", "dummyDrawingDir", "手書きファイルの保存先")),
                            image, Clock.System.now().toEpochMilliseconds()) {
                            val text = "手書き画像のコピーを保存できませんでした（添付はそのままです）"
                            if (shown.value) message = text else features.notify(text)
                        }
                    }
                    saved
                }, onBack = { drawing = false },
                    // The reference help's 手書き section, not としあき(仮)'s whole help (L70).
                    helpSectionId = TOSHIAKI_DRAWING_HELP_SECTION,
                    // A drawing lost with the app is offered back the next time (L69).
                    recoveryFileSystem = features.fileSystem)
            }
        }
    }
    upsAttachment?.let { image -> FutachaAppLockAwareWindow {
        ToshiakiUpsUploadDialog(image.fileName, upsComment, upsDeleteKey,
            onCommentChange = { upsComment = it }, onDeleteKeyChange = { upsDeleteKey = it },
            onCancel = { upsAttachment = null }, onSubmit = {
                val client = features.httpClient
                if (client == null) message = "通信機能を利用できません"
                else if (!busy) {
                    val uploadComment = upsComment
                    val deleteKey = upsDeleteKey
                    upsAttachment = null
                    // The upload is the newest change of what あぷ小 adds to the body: a reset since keeps the body empty.
                    val request = work.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
                    val job = work.start(scope, request) {
                        try {
                            val fileName = uploadCompatUps(client, image, uploadComment, deleteKey, features.appVersion).getOrThrow()
                            message = if (work.commitNow(request) { onCommentChange(appendCompatPostText(latestComment, fileName)) }) {
                                "$fileName をアップロードしました"
                            } else "$fileName をあぷ小へ上げましたが、入力をクリアしたので本文には足していません"
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { message = failure.message ?: "操作に失敗しました" }
                    }
                    if (job != null) {
                        busy = true
                        job.invokeOnCompletion { busy = false }
                    }
                }
            })
    } }
    sendConfirmation?.let { (confirmation, asConfirmed) -> FutachaAppLockAwareWindow {
        AlertDialog(onDismissRequest = { sendConfirmation = null }, title = { Text("投稿の確認") },
            text = { Text(confirmation) }, confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    sendConfirmation = null
                    if (work.isAsConfirmed(asConfirmed)) onSubmit()
                    else message = com.valoser.futacha.shared.ui.picker.POST_FORM_CHANGED_SINCE_CONFIRMATION
                }) { Text("送信する") }
            }, dismissButton = { TextButton(onClick = { sendConfirmation = null }) { Text("キャンセル") } })
    } }
    if (busy) FutachaAppLockAwareWindow {
        AlertDialog(onDismissRequest = {}, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
    }
    message?.let { text -> FutachaAppLockAwareWindow {
        AlertDialog(onDismissRequest = { message = null }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("閉じる") } })
    } }
}

/**
 * The post toolbar's items as ふたちゃ names them. Its "discard" only closes the post screen and keeps the text and the
 * attachment for later (the decision for L33), so it is named "閉じる" (its icon is already a close mark); としあき(仮)'s
 * asks and discards, and keeps its name.
 */
internal fun futachaPostToolbarMaster(): List<ClassicToolbarMasterItem> =
    classicToolbarMaster(ClassicToolbarSurface.POST).map { if (it.key == "discard") it.copy(label = "閉じる") else it }

/** Gemini 12-07 r2 R2-H1: how long a reopened form waits for its held あいもげ pictures to come back to it. */
