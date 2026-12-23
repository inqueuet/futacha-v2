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
    editPreferenceNow: suspend (String, com.valoser.futacha.shared.classic.StoredEdit) -> FtutterStoredWrite,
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
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    @com.valoser.futacha.shared.util.OutlivesTheScreen sendPost: suspend (FtutterPostTarget, FtutterPostInput) -> Result<String?>,
    appNavigation: FtutterAppNavigationState,
) {
    val failedPosts = appDialogs.failedPosts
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
            // The app ended while this sheet's post was being sent: it may be up already.
            com.valoser.futacha.shared.ui.picker.PostSendLeftoverNotice(mediaServices?.store, ftutterPostSendKey(target))
            // The draft this sheet knows to be stored: the one it opened with, then each one it saved.
            val knownStored = remember(draftKey) { arrayOf(drafts[draftKey] ?: FtutterDraft()) }
            // The draft stored as this sheet's post began to go: older than the post, it goes with it. The one read at the
            // opening stood here, and a beginning kept while typing (the rest refused) came back after the post went.
            val storedAtSend = remember(draftKey) { arrayOfNulls<FtutterDraft>(1) }
            // [onlyOver]: the write goes only while the stored draft is this or the one at the send's start (a clear after a send).
            suspend fun saveDraftOver(draft: FtutterDraft, announce: Boolean, onlyOver: FtutterDraft?): FtutterDraftSave {
                // 下書きは切らず、古いものも落とさない。入らない時は丸ごと断り、閉じる時と、打っている間の最初の 1 回に伝える
                // （文はまだ欄にある）。保存されている下書きに当てる（監査M5：打っている間も残すので、画面の古い値から作ると
                // 他の下書きを戻してしまう）。書けたかどうかを答え、シートは書けた時だけ「残した」として閉じる。
                var refused = false
                var newer = false
                val written = editPreferenceNow(FtutterKeys.DRAFTS) { stored ->
                    val read = readFtutterDrafts(stored)
                    if (onlyOver != null && !ftutterDraftStillSent(read.items.toMap(), draftKey, onlyOver, storedAtSend[0])) {
                        newer = true
                        return@editPreferenceNow null
                    }
                    val update = ftutterDraftsUpdate(read.items.toMap(), draftKey, draft)
                    if (update.refused) {
                        if (announce || !draftRefusalTold) ftutterDraftsNotice(update)?.let { notice = it }
                        draftRefusalTold = true
                        refused = true
                        return@editPreferenceNow null
                    }
                    draftRefusalTold = false
                    if (update.encoded == stored) null else com.valoser.futacha.shared.classic.StoredRewrite.from(read, update.encoded)
                }
                if (written == FtutterStoredWrite.Failed && announce) notice = FTUTTER_DRAFT_WRITE_FAILED_NOTICE
                if (newer && written != FtutterStoredWrite.Failed) return FtutterDraftSave.Newer
                return ftutterDraftSaveOf(written, refused).also { saved ->
                    // The kept draft is newer than a failed post's text: the sheet comes back with it.
                    if (saved == FtutterDraftSave.Saved) {
                        knownStored[0] = draft
                        failedPosts.textKept(draftKey, draft)
                    }
                }
            }
            val saveDraft = object : FtutterDraftSaver {
                override suspend fun save(draft: FtutterDraft, announce: Boolean) = saveDraftOver(draft, announce, onlyOver = null)
                // One end for the open sheet and the one that is gone: the record of the send goes once its text is out of
                // the draft (cleared, or a newer draft stays). Only the open sheet took it off.
                @com.valoser.futacha.shared.util.OutcomeOfARequest
                override suspend fun clearSent(sent: FtutterDraft): FtutterDraftSave = saveDraftOver(FtutterDraft(), false, onlyOver = sent).also { cleared ->
                    if (cleared == FtutterDraftSave.Saved || cleared == FtutterDraftSave.Newer) mediaServices?.store?.let {
                        com.valoser.futacha.shared.ui.picker.PostSendMarks(it).sentDraftCleared(ftutterPostSendKey(target))
                    }
                }
                // None stored is the empty draft: an empty sheet left unchanged writes nothing either.
                override val storedAtOpen: FtutterDraft get() = drafts[draftKey] ?: FtutterDraft()
            }
            // スレ立ての後に新しいスレッドを開くのは、書き込み画面が開いたまま送り終えた時だけ（閉じた後は移らない）。
            fun afterSent(posted: String?, screenOpen: Boolean) {
                failedPosts.ended(draftKey)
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
                        if (screenOpen && !posted.isNullOrBlank()) openThread(board, FtutterThreadRef(board.id, posted, title = ""), FtutterScreen.Catalog(board.id))
                        else catalogHolder.refreshTick++
                    }
                }
            }
            FtutterPostDialog(
                target = target,
                boardUrl = board.url,
                boardName = board.name,
                // A post that failed comes back with the text it was sent with, not what the drafts hold (a refused save
                // left them older).
                initialDraft = failedPosts.of(draftKey)?.draft ?: drafts[draftKey] ?: FtutterDraft(),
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
                onSaveDraft = saveDraft,
                // 送信は書き込み画面より長く続ける。画面を閉じた後に送り終えた時は、下書きを消して結果をアプリの知らせで伝える
                // （送る前に本文は下書きへ入れてあるので、失敗した時は下書きに残る）。
                onSend = { input ->
                    storedAtSend[0] = knownStored[0]
                    com.valoser.futacha.shared.ui.futaber.futaberSendOutlivingScreen(
                        scope = lastingWork,
                        send = { sendPost(target, input) },
                        screenStillOpen = { postRequest?.first == target },
                        onSentAway = { posted ->
                            afterSent(posted, screenOpen = false)
                            lastingWork.launch {
                                // Told after the post's own notice: the draft that comes back the next time was sent.
                                when (saveDraft.clearSent(input.draft)) {
                                    FtutterDraftSave.Refused, FtutterDraftSave.Failed -> notice = FTUTTER_POSTED_DRAFT_KEPT_NOTICE
                                    // Cleared, or a draft written since stays (it is not the sent text).
                                    FtutterDraftSave.Saved, FtutterDraftSave.Newer -> Unit
                                }
                            }
                        },
                        onFailedAway = { failure ->
                            // As a failure on the open sheet: the picture is nowhere but here.
                            val dropped = failedPosts.failed(draftKey, FtutterFailedPost(input.draft, input.image))
                            notice = listOfNotNull(
                                ftutterPostFailureToast(failure).text, ftutterFailedPicturesDroppedNotice(dropped).takeIf { dropped > 0 },
                            ).joinToString("\n")
                        },
                    )
                },
                onSent = { posted ->
                    postRequest = null
                    afterSent(posted, screenOpen = true)
                },
                onSentDraftKept = { notice = FTUTTER_POSTED_DRAFT_KEPT_NOTICE },
                onDismiss = { postRequest = null; failedPosts.ended(draftKey) },
                initialImage = failedPosts.of(draftKey)?.image,
                onFailed = { toast, draft, image ->
                    val dropped = failedPosts.failed(draftKey, FtutterFailedPost(draft, image))
                    postRequest = null
                    notice = toast.text
                    // Said after the server's text, as the follow-up is: older failed posts lost their pictures.
                    if (dropped > 0) scope.launch {
                        delay(FTUTTER_POST_FOLLOW_UP_DELAY_MS * (if (toast.followUp != null) 2 else 1))
                        notice = ftutterFailedPicturesDroppedNotice(dropped)
                    }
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
                    // コピーは lastingWork で書き、書き込み画面やモードが先に閉じても最後まで書く。その時の失敗はアプリの知らせ（L39）。
                    val fs = mediaServices?.fileSystem
                    val location = com.valoser.futacha.shared.ui.futaber.futaberDrawingCopyLocation(preferences)
                    if (fs == null || location == null) null else {
                        val copy = kotlinx.coroutines.CompletableDeferred<String?>()
                        com.valoser.futacha.shared.ui.toshiaki.launchCompatDrawingCopy(lastingWork, fs, location, image,
                            kotlin.time.Clock.System.now().toEpochMilliseconds()) { copy.complete(FTUTTER_HANDWRITING_COPY_FAILURE) }
                            ?.invokeOnCompletion { copy.complete(null) }
                        try {
                            copy.await()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            val _ = lastingWork.launch { copy.await()?.let { notice = it } }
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
