package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.futaber.FutaberMediaServices
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.ui.isMockBoard
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.PreferredFileManager
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun FtutterPostRequestHost(
    appVersion: String,
    boards: List<BoardSummary>,
    catalogHolder: FtutterCatalogHolder,
    countStat: (String) -> Unit,
    deleteKey: String?,
    editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit) -> Unit,
    extensions: FtutterExtensions,
    appDialogs: FtutterAppDialogState,
    httpClient: FutachaHttp?,
    mediaServices: FutaberMediaServices?,
    noticeRef: StateRef<String?>,
    openThreadFn: (BoardSummary, FtutterThreadRef, FtutterScreen, Boolean, Boolean) -> Unit,
    pickerPreferenceRef: StateRef<AttachmentPickerPreference>,
    preferences: Map<String, String>,
    preferredFileManagerRef: StateRef<PreferredFileManager?>,
    repository: BoardRepository,
    savePreference: (String, String) -> Unit,
    scope: CoroutineScope,
    sendPost: suspend (FtutterPostTarget, FtutterPostInput) -> Result<String?>,
    appNavigation: FtutterAppNavigationState,
) {
    var failedAttachment by appDialogs.failedAttachmentState
    var notice by noticeRef
    val pickerPreference by pickerPreferenceRef
    var postRequest by appDialogs.postRequestState
    val preferredFileManager by preferredFileManagerRef
    var threadRefreshSignal by appNavigation.threadRefreshSignalState
    fun openThread(board: BoardSummary, ref: FtutterThreadRef, back: FtutterScreen, refreshOnOpen: Boolean = true, startAtTop: Boolean = true): Unit = openThreadFn(board, ref, back, refreshOnOpen, startAtTop)
    postRequest?.let { (target, quote) ->
        val board = boards.firstOrNull { it.id == target.boardId }
        if (board == null) {
            postRequest = null
        } else {
            val draftKey = ftutterDraftKey(target, board.url)
            val drafts = remember(draftKey) { parseFtutterDrafts(preferences[FtutterKeys.DRAFTS]) }
            // Whether the refusal to keep this draft was told while typing (told once, again when the sheet closes).
            var draftRefusalTold by remember(draftKey) { mutableStateOf(false) }
            var capabilities by remember(draftKey) { mutableStateOf(com.valoser.futacha.shared.network.defaultBoardPostingCapabilities(board.url)) }
            LaunchedEffect(draftKey) {
                if (board.isMockBoard()) return@LaunchedEffect
                try {
                    capabilities = repository.getPostingCapabilities(ftutterNetworkUrl(board.url), (target as? FtutterPostTarget.Reply)?.threadId)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // 取れなければ板の既定の上限のまま。
                }
            }
            FtutterPostDialog(
                target = target,
                boardUrl = board.url,
                boardName = board.name,
                initialDraft = drafts[draftKey] ?: FtutterDraft(),
                quote = quote,
                deleteKey = deleteKey.orEmpty(),
                confirmBeforePost = preferences.ftutterBool(FtutterKeys.CONFIRM_BEFORE_POST, false),
                capabilities = capabilities,
                pickerPreference = pickerPreference,
                preferredFileManagerPackage = preferredFileManager?.packageName,
                deviceInfo = {
                    val platform = com.valoser.futacha.shared.ui.toshiaki.toshiakiPostDeviceInfo(appVersion)
                    ftutterDeviceInfoText(appVersion, platform)
                },
                uploadUps = httpClient?.let { client ->
                    { image, key -> com.valoser.futacha.shared.ui.toshiaki.uploadCompatUps(client, image, "", key, appVersion) }
                },
                onDeleteKeyChange = { savePreference(FtutterKeys.DELETE_KEY, it) },
                onSaveDraft = { draft, announce ->
                    // 下書きは切らず、古いものも落とさない。入らない時は丸ごと断り、閉じる時と、打っている間の最初の 1 回に伝える
                    // （文はまだ欄にある）。保存されている下書きに当てる（監査M5：打っている間も残すので、画面の古い値から作ると
                    // 他の下書きを戻してしまう）。
                    editPreference(FtutterKeys.DRAFTS) { stored ->
                        val read = readFtutterDrafts(stored)
                        val update = ftutterDraftsUpdate(read.items.toMap(), draftKey, draft)
                        if (update.refused) {
                            if (announce || !draftRefusalTold) ftutterDraftsNotice(update)?.let { notice = it }
                            draftRefusalTold = true
                            return@editPreference null
                        }
                        draftRefusalTold = false
                        if (update.encoded == stored) null else com.valoser.futacha.shared.classic.StoredRewrite.from(read, update.encoded)
                    }
                },
                onSend = { input -> sendPost(target, input) },
                onSent = { posted ->
                    postRequest = null
                    failedAttachment = null
                    when (target) {
                        is FtutterPostTarget.Reply -> {
                            countStat(FtutterKeys.STATS_REPLIED)
                            notice = "書き込みました"
                            threadRefreshSignal++
                        }
                        is FtutterPostTarget.Create -> {
                            countStat(FtutterKeys.STATS_CREATED)
                            catalogHolder.afterThreadCreated()
                            notice = "書き込みました"
                            // スレ立ての後は新しいスレッドを開く（原作は新順のカタログから探して開く）。
                            if (!posted.isNullOrBlank()) openThread(board, FtutterThreadRef(board.id, posted, title = ""), FtutterScreen.Catalog(board.id))
                            else catalogHolder.refreshTick++
                        }
                    }
                },
                onDismiss = { postRequest = null; failedAttachment = null },
                initialImage = failedAttachment?.takeIf { it.first == draftKey }?.second,
                onFailed = { toast, image ->
                    failedAttachment = image?.let { draftKey to it }
                    postRequest = null
                    notice = toast.text
                    // 原作はipの拒否の後に、続けて別のトーストで案内を出す（M37）。
                    toast.followUp?.let { followUp ->
                        scope.launch {
                            delay(FTUTTER_POST_FOLLOW_UP_DELAY_MS)
                            notice = followUp
                        }
                    }
                },
                handwritingEnabled = FtutterExtension.HANDWRITING in extensions,
                onHandwritingSaved = { image ->
                    // 失敗の文は書き込み画面の中に出す（L22。アプリの知らせはダイアログの背面に隠れ、4秒で消えていた）。
                    // コピーはこのモードのスコープで書き、書き込み画面が先に閉じても最後まで書く。その時の失敗はアプリの知らせ（L39）。
                    val fs = mediaServices?.fileSystem
                    val location = com.valoser.futacha.shared.ui.futaber.futaberDrawingCopyLocation(preferences)
                    if (fs == null || location == null) null else {
                        val copy = kotlinx.coroutines.CompletableDeferred<String?>()
                        com.valoser.futacha.shared.ui.toshiaki.launchCompatDrawingCopy(scope, fs, location, image,
                            kotlin.time.Clock.System.now().toEpochMilliseconds()) { copy.complete(FTUTTER_HANDWRITING_COPY_FAILURE) }
                            ?.invokeOnCompletion { copy.complete(null) }
                        try {
                            copy.await()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            scope.launch { copy.await()?.let { notice = it } }
                            throw cancelled
                        }
                    }
                },
                // アプリと一緒に消えた手書きを、次に開いた時に復元できるよう残す（L69）。
                drawingRecoveryFileSystem = mediaServices?.fileSystem
            )
        }
    }
}
