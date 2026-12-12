package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.service.*
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.toshiaki.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY

internal enum class FutachaPageSaveMode(val label: String) {
    HTML("HTMLのみ"), THUMBNAILS("HTMLとサムネイル"), ALL("HTMLと全メディア")
}

internal fun ThreadPage.postsForFutachaSave(mode: FutachaPageSaveMode) = posts.map { post ->
    post.copy(imageUrl = post.imageUrl.takeIf { mode == FutachaPageSaveMode.ALL },
        thumbnailUrl = post.thumbnailUrl.takeIf { mode != FutachaPageSaveMode.HTML },
        attachments = post.attachments.takeIf { mode != FutachaPageSaveMode.HTML }.orEmpty())
}

/** R-1c: what 「失敗分を再試行」 saves again: the failed media, into the same place, as the [attempt]-th retry. */
internal data class FutachaMediaOnlyRetry(
    val kind: FutachaMediaOnlySaveKind,
    val location: com.valoser.futacha.shared.model.SaveLocation?,
    val urls: List<String>,
    val attempt: Int
)

@Composable
internal fun FutachaPageSaveDialog(features: FutachaSharedFeatures, page: ThreadPage,
    boardKey: String, boardName: String, boardUrl: String, title: String, onDismiss: () -> Unit,
    /** When set, the dialog also offers MHT (one file); [fullImages] says whether the full-size pictures are taken. */
    onSaveMht: ((fullImages: Boolean) -> Unit)? = null,
    /** When true, also offers 「メディアのみ（ZIP）／（フォルダ）」 (ふたちゃ, and ふたばー風 with its extension on; other callers keep the old list). */
    offerMediaOnly: Boolean = false) {
    val client = features.httpClient
    val fs = features.fileSystem
    if (client == null || fs == null) {
        FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss, text = { Text("保存機能を利用できません") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }) }
        return
    }
    val saver = remember(client, fs) { ThreadSaveService(client, fs) }
    val progress by saver.saveProgress.collectAsState()
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val mediaOnlyProgressFlow = remember { kotlinx.coroutines.flow.MutableStateFlow<com.valoser.futacha.shared.model.SaveProgress?>(null) }
    val mediaOnlyProgress by mediaOnlyProgressFlow.collectAsState()
    var mediaOnlyRunning by remember { mutableStateOf(false) }
    val destination = rememberCompatManualSaveDestinationLauncher(features.store, features.preferences) {
        message = it.message ?: "保存先を記録できませんでした"
    }
    // R-1c: the media of the last media-only save that failed, offered to 「失敗分を再試行」 with the message.
    var mediaOnlyRetry by remember { mutableStateOf<FutachaMediaOnlyRetry?>(null) }
    fun startMediaOnly(kind: FutachaMediaOnlySaveKind, location: com.valoser.futacha.shared.model.SaveLocation?,
        retry: FutachaMediaOnlyRetry?) {
        mediaOnlyProgressFlow.value = null
        mediaOnlyRunning = true
        mediaOnlyRetry = null
        var savedSoFar = 0
        job = scope.launch {
            try {
                val outcome = runFutachaMediaOnlySave(kind, page, boardKey, boardName, title, location,
                    client, fs, mediaOnlyProgressFlow, onSaved = { savedSoFar = it },
                    includeNewsImages = com.valoser.futacha.shared.site.isAimogeNewsBoard(boardUrl),
                    onlyUrls = retry?.urls, retryAttempt = retry?.attempt)
                message = outcome.message
                mediaOnlyRetry = outcome.failedUrls.takeIf { it.isNotEmpty() }?.let {
                    FutachaMediaOnlyRetry(kind, location, it, (retry?.attempt ?: 0) + 1)
                }
            } catch (cancelled: CancellationException) {
                // As としあき(仮) says it: what was saved before the cancel stays, and is counted (L74).
                message = com.valoser.futacha.shared.ui.toshiaki.toshiakiThreadSaveCancellationMessage(savedSoFar)
                throw cancelled
            }
            catch (failure: Exception) { message = failure.message ?: "保存できませんでした" }
            finally { job = null; mediaOnlyRunning = false }
        }
    }
    if (job == null && message == null) FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss, title = { Text("保存形式") }, text = {
        Column { FutachaPageSaveMode.entries.forEach { mode -> TextButton(onClick = {
            destination { location -> job = scope.launch {
                try {
                    val result = runProtectedThreadSave(title, saver.saveProgress) {
                        saver.saveThread(page.threadId, boardKey, boardName, boardUrl, title, page.expiresAtLabel,
                            page.postsForFutachaSave(mode), isTruncated = page.isTruncated,
                            truncationReason = page.truncationReason, baseSaveLocation = location,
                            baseDirectory = MANUAL_SAVE_DIRECTORY, writeMetadata = true,
                            rawHtmlOptions = RawHtmlSaveOptions(enable = true, stripExternalResources = true),
                            limits = ThreadSaveLimits(
                                maxMediaItems = if (mode == FutachaPageSaveMode.HTML) 0 else ThreadSaveService.DEFAULT_MAX_MEDIA_ITEMS,
                                downloadFullMedia = mode == FutachaPageSaveMode.ALL
                            ),
                            storageOptions = buildManualThreadSaveStorageOptions(boardKey, page.threadId))
                    }
                    message = result.fold({ completeCompatThreadSave(it, fs, location) }, { it.message ?: "保存できませんでした" })
                } catch (cancelled: CancellationException) {
                    // The wording of としあき(仮) (L74).
                    message = com.valoser.futacha.shared.ui.toshiaki.toshiakiThreadSaveCancellationMessage(); throw cancelled
                }
                catch (failure: Exception) { message = failure.message ?: "保存できませんでした" }
                finally { job = null }
            } }
        }) { Text(mode.label) } }
            if (offerMediaOnly) FutachaMediaOnlySaveKind.entries.forEach { kind -> TextButton(onClick = {
                destination { location -> startMediaOnly(kind, location, null) }
            }) { Text(kind.label) } }
            if (onSaveMht != null) {
                TextButton(onClick = { onSaveMht(false) }) { Text("MHT（1ファイル・サムネイル）") }
                TextButton(onClick = { onSaveMht(true) }) { Text("MHT（1ファイル・全画像）") }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }) }
    if (job != null) FutachaAppLockAwareWindow {
        SaveProgressDialog(if (mediaOnlyRunning) mediaOnlyProgress else progress, onDismissRequest = {}, onCancelRequest = { job?.cancel() })
    }
    message?.let { text -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss,
        text = { Text(text, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } },
        dismissButton = mediaOnlyRetry?.let { retry -> {
            TextButton(onClick = {
                message = null
                startMediaOnly(retry.kind, retry.location, retry)
            }) { Text("失敗分を再試行") }
        } }) } }
}
