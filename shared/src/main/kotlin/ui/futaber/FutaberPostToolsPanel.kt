package com.valoser.futacha.shared.ui.futaber

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.CookiePostingRecoveryGuidance
import com.valoser.futacha.shared.ui.board.buildCookiePostingRecoveryFallbackGuidance
import com.valoser.futacha.shared.ui.board.buildCookiePostingRecoveryGuidance
import com.valoser.futacha.shared.ui.board.rememberAttachmentPickerLauncher
import com.valoser.futacha.shared.ui.board.shouldOfferCookieManagerForPostingFailure
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_DRAWING_HELP_SECTION
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostDrawingScreen
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsUploadDialog
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPalette
import com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette
import com.valoser.futacha.shared.ui.toshiaki.appendCompatPostText
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPostDeviceInfo
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.ui.toshiaki.fetchCompatPostNetworkInfo
import com.valoser.futacha.shared.ui.toshiaki.normalizeCompatSpeechResult
import com.valoser.futacha.shared.ui.toshiaki.parseCompatSaveLocation
import com.valoser.futacha.shared.ui.toshiaki.launchCompatDrawingCopy
import com.valoser.futacha.shared.ui.toshiaki.rememberCompatSpeechRecognizer
import com.valoser.futacha.shared.ui.toshiaki.uploadCompatUps
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/*
 * The B2 batch of the mode parity work (docs/mode-feature-parity-plan-2026-10-12.md §5.3): the posting aids of the other
 * modes on the write screen.
 *  - P10 手書き: the shared drawing screen, opened from the attach button. A reply on a board whose replies take no file
 *    (img's) gets it by a plain tap even with the extension off (otherwise that reply has no way to attach anything).
 *  - P11 あぷ小・音声入力・回線情報・機種情報, and the Cookie guidance after a failed post: behind the extension
 *    "書き込みツール" (off by default). L-B8: the tools are at the end of the camera's black menu (the long press is gone).
 * Nothing new is sent: the shared upload, network-information and drawing functions are called as the other modes call them.
 */

private const val FUTABER_POST_TOOLS_PANEL_TAG = "FutaberPostToolsPanel"

/** What the write screen's tools need from the mode (all optional: without them only the drawing is offered). */
internal data class FutaberPostTools(
    /** The extension "書き込みツール" (long press on the attach button, the Cookie guidance). */
    val enabled: Boolean = false,
    val httpClient: FutachaHttp? = null,
    val fileSystem: FileSystem? = null,
    /** "手書きファイルの保存先" of the shared settings: a copy of each drawing goes there when it is set. */
    val drawingCopyLocation: SaveLocation? = null,
    val appVersion: String = "1.0",
    val cookieRepository: CookieRepository? = null,
    /** Opens the Cookie management page; null when there is none. */
    val openCookies: (() -> Unit)? = null,
    val pickerPreference: AttachmentPickerPreference = AttachmentPickerPreference.MEDIA,
    val preferredFileManagerPackage: String? = null
)

/** The shared "手書きファイルの保存先" (as the other modes read it). */
internal fun futaberDrawingCopyLocation(preferences: Map<String, String>): SaveLocation? =
    parseCompatSaveLocation(preferences.classicPreferenceValue("storage", "dummyDrawingDir", "手書きファイルの保存先"))

// L-B8 (M37): the attach button's tap opens the camera's black menu (FutaberPostTools.kt: futaberCameraMenu). The tools
// that the long press opened before (with the extension 「書き込みツール」) are at the end of that menu, and 手書き is there
// on a board whose replies take no file (img's), as the tap offered it before.

/** The device line for a post: the same as ふたちゃ writes (this mode is part of the ふたちゃ app). */
internal fun futaberDeviceInfoText(platformText: String): String =
    platformText.replace("ふたば＠アプリ としあき(仮)", "ふたちゃ")

/** The network-information request names the app as ふたちゃ and としあき(仮) do. */
internal fun futaberNetworkInfoUserAgent(appVersion: String): String = "Futacha/$appVersion"

/** Whether a failed post should offer the Cookie guidance: the reason, or the error under it, says the Cookies need a look. */
internal fun futaberOffersCookieGuidance(failure: Throwable?): Boolean {
    if (failure == null) return false
    return shouldOfferCookieManagerForPostingFailure(failure) ||
        failure.cause?.let(::shouldOfferCookieManagerForPostingFailure) == true
}

/** The state of the tools of one write screen. */
@Stable
internal class FutaberPostToolsState {
    /** The camera's menu is open over this point (the camera button's top middle, in the root's coordinates); null = shut. */
    var cameraMenu by mutableStateOf<FutaberAnchor?>(null)
    /** Where the camera button is now (it moves with the keyboard's slide): the open menu follows it. */
    var cameraAnchor by mutableStateOf<FutaberAnchor?>(null)
    var drawing by mutableStateOf(false)
    var upsImage by mutableStateOf<SanitizedAttachment?>(null)
    var upsComment by mutableStateOf("")
    var upsDeleteKey by mutableStateOf("")
    var busy by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var cookieGuidanceOpen by mutableStateOf(false)
}

@Composable
internal fun rememberFutaberPostToolsState(): FutaberPostToolsState = remember { FutaberPostToolsState() }


/**
 * A chrome colour with white text at 4.5:1 or more in every theme: the shared drawing screen writes its top bar white,
 * and this mode's light bars are white too. The theme's own strong colours are tried first.
 */
internal fun futaberWhiteTextChrome(colors: FutaberColors): Color =
    listOf(colors.navBar, colors.iosBlue, colors.accent, colors.destructive)
        .firstOrNull { futaberContrastWithWhite(it) >= 4.5f } ?: Color(0xFF2B2F33)

internal fun futaberContrastWithWhite(color: Color): Float = 1.05f / (color.luminance() + 0.05f)

/** The palette of the shared drawing screen: this mode's colours, with a top bar its white text can be read on. */
internal fun futaberDrawingPalette(colors: FutaberColors): ToshiakiPalette =
    futaberMediaPalette(colors).copy(chrome = futaberWhiteTextChrome(colors), statusBarChrome = futaberWhiteTextChrome(colors))

/**
 * The sheet, the drawing screen, the あぷ小 dialog and the messages of the tools. Placed last inside the write screen's
 * full-screen box (the sheet covers it).
 */
@OptIn(ExperimentalTime::class)
@Composable
internal fun FutaberPostToolsHost(
    /** Which writing this is (its thread or new thread): two of one board are two forms. */
    formKey: Any?,
    /** The draft being written, the same in every process: what its あいもげ pictures are kept under. */
    draftKey: String,
    state: FutaberPostToolsState,
    tools: FutaberPostTools,
    handwritingOnly: Boolean,
    comment: String,
    onCommentChange: (String) -> Unit,
    deleteKey: String,
    onPickFile: () -> Unit,
    /** The writing's attachment work: the several-picture and あぷ小 picks ask their changes through it (PostFormWork). */
    work: com.valoser.futacha.shared.ui.picker.PostFormWork,
    /** Takes the first picture of a several-picture pick inside its change: true only once it is the attachment. */
    takePicture: suspend (ImageData, AttachmentRequest) -> Boolean,
    /** A saved drawing, handed to the writing as a new change of the attachment. */
    onDrawingSaved: suspend (ImageData) -> com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved,
    /** The board's address, for the Cookie guidance (whether this board's posting Cookies are kept). */
    boardUrl: String = "",
    /** The camera menu's 最近の画像・ライブラリ (the OS photo picker, L-B8 M37). */
    onPickPhoto: () -> Unit = onPickFile,
    /** The writing's attachment now, for a multiple pick. */
    currentAttachment: SanitizedAttachment? = null,
    /** P12-12: what the attachment does to its first picture, for the あいもげ 2nd and 3rd pictures. */
    prepareExtra: suspend (ImageData) -> Result<SanitizedAttachment> = { SanitizedAttachment.picked(it) }
) {
    com.valoser.futacha.shared.ui.ReportPostingInFlight(state.busy)
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val colors = LocalFutaberColors.current
    val scope = rememberCoroutineScope()
    val appTasks = LocalFutaberAppTasks.current
    // Whether these tools are still on screen, for a late result (L39).
    val shown = remember { mutableStateOf(true) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { shown.value = false } }
    val latestComment by rememberUpdatedState(comment)
    val latestOnCommentChange by rememberUpdatedState(onCommentChange)
    fun perform(block: suspend () -> Unit) {
        if (state.busy) return
        state.busy = true
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Throwable) {
                Logger.e(FUTABER_POST_TOOLS_PANEL_TAG, "A posting tool failed", failure)
                state.message = failure.message ?: "操作に失敗しました"
            } finally { state.busy = false }
        }
    }
    val speech = rememberCompatSpeechRecognizer(
        onResult = { latestOnCommentChange(appendCompatPostText(latestComment, normalizeCompatSpeechResult(it))) },
        onError = { state.message = it }
    )
    val pickUps = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = work,
        piece = com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD,
        preference = tools.pickerPreference,
        maxBytes = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_PICKER_MAX_BYTES,
        preferredFileManagerPackage = tools.preferredFileManagerPackage,
        onSelectionError = { state.message = it },
        // Within the pick's own change: picking again cancels this preparation, so an older picture never lands last.
        onImageSelected = { picked, request ->
            // S-1: the location is removed as from the attachment (always in this mode); never uploaded as picked.
            when (val pick = com.valoser.futacha.shared.ui.toshiaki.prepareCompatUpsPick(picked, FUTABER_UPS_STRIP)) {
                com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.StripFailed -> state.message = "画像の位置情報を削除できませんでした"
                com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.TooLarge -> state.message = "あぷ小は3000KBまでです"
                is com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.Ready -> {
                    val prepared = pick.prepared
                    val _ = work.commitNow(request) {
                        if (prepared.shrunk) state.message = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_SHRUNK_NOTICE
                        state.upsComment = ""
                        state.upsDeleteKey = deleteKey
                        state.upsImage = prepared.image
                    }
                }
            }
        }
    )
    val isAimogeBoard = remember(boardUrl) { com.valoser.futacha.shared.site.boardSiteOf(boardUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE }
    val latestAttachment by rememberUpdatedState(currentAttachment)
    val aimogeExtrasOwner = com.valoser.futacha.shared.ui.toshiaki.rememberAimogeExtrasOwner(
        currentAttachment, boardUrl, formKey,
        kept = com.valoser.futacha.shared.ui.toshiaki.rememberAimogeExtrasKeptIn(tools.fileSystem, boardUrl, "futaber:$draftKey")
    ) { state.message = it }
    val pickMany = com.valoser.futacha.shared.ui.board.rememberMultipleImagePickerLauncher(
        maxCount = com.valoser.futacha.shared.ui.toshiaki.toshiakiMultiPickMax(isAimogeBoard),
        maxBytes = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_PICKER_MAX_BYTES,
        work = work,
        restGoWithTheFirst = isAimogeBoard,
        firstIsTheAttachment = { latestAttachment == null && !handwritingOnly },
        onSelectionError = { state.message = it },
        // Runs as the pick's change, asked for as the picker opened: what the writing had then decides where they go.
        onImagesSelected = { picked, notice, request ->
            // A pick that arrives while another tool runs is dropped, as before; its temp files go with it.
            if (state.busy) {
                withContext(Dispatchers.IO) { picked.forEach(com.valoser.futacha.shared.util.PickedPicture::discard) }
                return@rememberMultipleImagePickerLauncher
            }
            state.busy = true
            try {
                val client = tools.httpClient
                val told = com.valoser.futacha.shared.ui.toshiaki.applyCompatPickedPictures(
                    picked, latestAttachment, !handwritingOnly, isAimogeBoard, boardUrl,
                    setAttachment = { image -> takePicture(image, request) },
                    upload = client?.takeUnless { request.fromEndedProcess }?.let { c -> { image -> uploadCompatUps(c, image, "", deleteKey, tools.appVersion).getOrThrow() } },
                    appendName = { name -> work.commitNow(request) { latestOnCommentChange(appendCompatPostText(latestComment, name)) } },
                    isLatest = { work.isLatest(request) },
                    owner = aimogeExtrasOwner,
                    prepareExtra = prepareExtra,
                    // S-1: the pictures going to あぷ小 lose their location as the attachment does.
                    prepareUpload = FUTABER_UPS_STRIP,
                    notice = notice
                ).ifEmpty { null }
                if (told != null) state.message = told
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // any tool's failure is told; a cancel goes on
                Logger.e(FUTABER_POST_TOOLS_PANEL_TAG, "A posting tool failed", failure)
                state.message = failure.message ?: "操作に失敗しました"
            } finally {
                state.busy = false
            }
        }
    )
    fun run(id: String) {
        state.cameraMenu = null
        when (id) {
            "recent", "library" -> onPickPhoto()
            "file" -> onPickFile()
            "tool-drawing" -> state.drawing = true
            "tool-ups" -> pickUps()
            "tool-multi" -> pickMany?.invoke() ?: run { state.message = "この端末では複数の画像を選べません" }
            "tool-voice" -> speech()
            "tool-network-info" -> perform {
                val info = fetchCompatPostNetworkInfo(tools.httpClient, futaberNetworkInfoUserAgent(tools.appVersion))
                latestOnCommentChange(appendCompatPostText(latestComment, info))
            }
            "tool-device-info" -> latestOnCommentChange(
                appendCompatPostText(latestComment, futaberDeviceInfoText(toshiakiPostDeviceInfo(tools.appVersion)))
            )
        }
    }
    state.cameraMenu?.let { opened ->
        val anchor = state.cameraAnchor ?: opened
        val entries = futaberCameraMenu(handwritingOnly, tools.enabled, canUpload = tools.httpClient != null)
        // The original's black menu over the camera (the keyboard stays up, as there): its items, then this app's tools.
        FutaberCalloutMenu(
            anchor = anchor,
            items = entries.map { entry ->
                FutaberCalloutItem(entry.id, entry.label, entry.enabled) {
                    // An img reply takes no file: the item says so (the picker would only be refused) and names the drawing.
                    if (entry.refused) { state.cameraMenu = null; state.message = FUTABER_REPLY_ATTACHMENT_REFUSED_MESSAGE }
                    else run(entry.id)
                }
            },
            onDismiss = { state.cameraMenu = null }
        )
    }
    if (state.drawing) {
        FutachaAppLockAwareWindow {
            Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                CompositionLocalProvider(LocalCompatibilityPalette provides remember(colors) { futaberDrawingPalette(colors) }) {
                    Surface(Modifier.fillMaxSize().testTag("futaber-post-drawing"), color = colors.background) {
                        ToshiakiPostDrawingScreen(
                            onSaved = { image ->
                                val saved = onDrawingSaved(image)
                                if (saved is com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved.NotAttached) return@ToshiakiPostDrawingScreen saved
                                state.drawing = false
                                // A copy for the person, only when "手書きファイルの保存先" is set; a failure keeps the attachment.
                                // Written afterwards on the app's scope (L39: the drawing screen waited for it).
                                tools.fileSystem?.let { fs ->
                                    launchCompatDrawingCopy(appTasks?.scope ?: compositionLastingWork, fs, tools.drawingCopyLocation, image,
                                        Clock.System.now().toEpochMilliseconds()) {
                                        Logger.w(FUTABER_POST_TOOLS_PANEL_TAG, "Failed to keep a copy of the drawing")
                                        val text = "手書き画像のコピーを保存できませんでした（添付はそのままです）"
                                        if (shown.value) state.message = text else appTasks?.notify?.invoke(text)
                                    }
                                }
                                saved
                            },
                            onBack = { state.drawing = false },
                            // The reference help's 手書き section, not としあき(仮)'s whole help (L70).
                            helpSectionId = TOSHIAKI_DRAWING_HELP_SECTION,
                            // A drawing lost with the app is offered back the next time (L69).
                            recoveryFileSystem = tools.fileSystem
                        )
                    }
                }
            }
        }
    }
    state.upsImage?.let { image ->
        CompositionLocalProvider(LocalCompatibilityPalette provides remember(colors) { futaberMediaPalette(colors) }) {
            ToshiakiUpsUploadDialog(
                fileName = image.fileName,
                comment = state.upsComment,
                deleteKey = state.upsDeleteKey,
                onCommentChange = { state.upsComment = it },
                onDeleteKeyChange = { state.upsDeleteKey = it },
                onCancel = { state.upsImage = null },
                onSubmit = {
                    val client = tools.httpClient
                    if (client == null) {
                        state.upsImage = null
                        state.message = "通信機能を利用できません"
                    } else if (!state.busy) {
                        val uploadComment = state.upsComment
                        val uploadKey = state.upsDeleteKey
                        state.upsImage = null
                        // The upload is the newest change of what あぷ小 adds to the text: a clear since keeps it empty.
                        val request = work.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
                        val job = work.start(scope, request) {
                            try {
                                val fileName = uploadCompatUps(client, image, uploadComment, uploadKey, tools.appVersion).getOrThrow()
                                state.message = if (work.commitNow(request) { latestOnCommentChange(appendCompatPostText(latestComment, fileName)) }) {
                                    "$fileName をアップロードしました"
                                } else "$fileName をあぷ小へ上げましたが、入力を消したので本文には足していません"
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                Logger.e(FUTABER_POST_TOOLS_PANEL_TAG, "A posting tool failed", failure)
                                state.message = failure.message ?: "操作に失敗しました"
                            }
                        }
                        if (job != null) {
                            state.busy = true
                            job.invokeOnCompletion { state.busy = false }
                        }
                    }
                }
            )
        }
    }
    if (state.busy) {
        FutachaAppLockAwareWindow {
            AlertDialog(
                onDismissRequest = {},
                containerColor = colors.bar,
                textContentColor = colors.body,
                text = { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("futaber-post-tool-busy"), color = colors.accent) },
                confirmButton = {}
            )
        }
    }
    state.message?.let { text ->
        FutachaAppLockAwareWindow {
            AlertDialog(
                onDismissRequest = { state.message = null },
                containerColor = colors.bar,
                textContentColor = colors.body,
                text = { Text(text, modifier = Modifier.testTag("futaber-post-tool-message")) },
                confirmButton = { TextButton(onClick = { state.message = null }) { Text("閉じる", color = colors.link) } }
            )
        }
    }
    if (state.cookieGuidanceOpen) {
        FutaberCookieGuidanceDialog(
            repository = tools.cookieRepository,
            boardUrl = boardUrl,
            onOpenCookies = tools.openCookies,
            onDismiss = { state.cookieGuidanceOpen = false }
        )
    }
}

/**
 * Under the reason of a failed post: "Cookieを確認" when the reason says the Cookies need a look (the extension
 * "書き込みツール" on, and a Cookie page to open). The guidance is the one ふたちゃ shows.
 */
@Composable
internal fun FutaberCookieGuidanceRow(state: FutaberPostToolsState, tools: FutaberPostTools, failure: Throwable?) {
    if (!tools.enabled || tools.openCookies == null || !futaberOffersCookieGuidance(failure)) return
    val colors = LocalFutaberColors.current
    TextButton(
        onClick = { state.cookieGuidanceOpen = true },
        modifier = Modifier.padding(horizontal = 4.dp).testTag("futaber-post-cookie")
    ) { Text("Cookieを確認", color = colors.link, fontSize = 14.sp) }
}

/** ふたちゃ's Cookie guidance (the same wording), in this mode's colours; nothing is counted or sent. */
@Composable
private fun FutaberCookieGuidanceDialog(
    repository: CookieRepository?,
    boardUrl: String?,
    onOpenCookies: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val colors = LocalFutaberColors.current
    var guidance by remember { mutableStateOf<CookiePostingRecoveryGuidance?>(null) }
    LaunchedEffect(repository, boardUrl) {
        guidance = if (repository == null) buildCookiePostingRecoveryFallbackGuidance() else runSuspendCatchingPreservingCancellation {
            val hasAny = repository.listCookies().isNotEmpty()
            val hasForBoard = boardUrl?.takeIf { it.isNotBlank() }?.let {
                repository.hasValidCookieFor(it, preferredNames = FUTABER_POSTING_COOKIE_NAMES)
            } ?: false
            buildCookiePostingRecoveryGuidance(hasAnyCookies = hasAny, hasPostingCookiesForBoard = hasForBoard)
        }.getOrElse { buildCookiePostingRecoveryFallbackGuidance() }
    }
    val shown = guidance ?: CookiePostingRecoveryGuidance("Cookieを確認しています", "保存済み Cookie の状態を確認しています。")
    FutachaAppLockAwareWindow {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = colors.bar,
            titleContentColor = colors.body,
            textContentColor = colors.body,
            modifier = Modifier.testTag("futaber-post-cookie-dialog"),
            title = { Text(shown.title) },
            text = { Text(shown.message) },
            confirmButton = {
                TextButton(
                    enabled = guidance != null && onOpenCookies != null,
                    onClick = { onDismiss(); onOpenCookies?.invoke() },
                    modifier = Modifier.testTag("futaber-post-cookie-open")
                ) { Text("Cookieを開く", color = colors.link) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("閉じる", color = colors.link) } }
        )
    }
}

/** The posting Cookies ふたちゃ's guidance looks for. */
private val FUTABER_POSTING_COOKIE_NAMES = setOf("posttime", "ptmt")

/**
 * S-1: what ふたばー風 and ふたったー風 do to a picture for あぷ小: the location/EXIF removal their attachment always gets
 * (no JPEG redraw: the uploaded file keeps its kind). Handwriting passes as it is.
 */
internal val FUTABER_UPS_STRIP: suspend (ImageData) -> Result<SanitizedAttachment> =
    { image -> SanitizedAttachment.picked(image) }
