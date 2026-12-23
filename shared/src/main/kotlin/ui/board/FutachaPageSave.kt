package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.launchAlwaysCleaning
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val progress by saver.saveProgress.collectAsStateWithLifecycle()
    // The saves run on lasting work: closing the dialog or leaving the thread does not stop one half way.
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var job by remember { mutableStateOf<Job?>(null) }
    val messages = com.valoser.futacha.shared.ui.rememberScreenMessage()
    var message by messages.state
    val mediaOnlyProgressFlow = remember { kotlinx.coroutines.flow.MutableStateFlow<com.valoser.futacha.shared.model.SaveProgress?>(null) }
    val mediaOnlyProgress by mediaOnlyProgressFlow.collectAsStateWithLifecycle()
    var mediaOnlyRunning by remember { mutableStateOf(false) }
    val destination = rememberCompatManualSaveDestinationLauncher(features.store, features.preferences) {
        message = it.message ?: "保存先を記録できませんでした"
    }
    // R-1c: the media of the last media-only save that failed, offered to 「失敗分を再試行」 with the message.
    var mediaOnlyRetry by remember { mutableStateOf<FutachaMediaOnlyRetry?>(null) }
    fun startMediaOnly(kind: FutachaMediaOnlySaveKind, location: com.valoser.futacha.shared.model.SaveLocation?,
        retry: FutachaMediaOnlyRetry?) {
        if (job?.isActive == true) return // a second press while one save runs starts nothing
        mediaOnlyProgressFlow.value = null
        mediaOnlyRunning = true
        mediaOnlyRetry = null
        var savedSoFar = 0
        // The outcome of a ZIP that took its name, told where no cancel cuts it short.
        var committedZip: FutachaMediaOnlySaveOutcome? = null
        fun show(outcome: FutachaMediaOnlySaveOutcome) {
            messages.tell(outcome.message)
            mediaOnlyRetry = outcome.failedUrls.takeIf { it.isNotEmpty() }?.let {
                FutachaMediaOnlyRetry(kind, location, it, (retry?.attempt ?: 0) + 1)
            }
        }
        job = lastingWork.asScope.launchAlwaysCleaning(cleanUp = { job = null; mediaOnlyRunning = false }) {
            try {
                show(runFutachaMediaOnlySave(kind, page, boardKey, boardName, title, location,
                    client, fs, mediaOnlyProgressFlow, onSaved = { savedSoFar = it },
                    includeNewsImages = com.valoser.futacha.shared.site.isAimogeNewsBoard(boardUrl),
                    onlyUrls = retry?.urls, retryAttempt = retry?.attempt, whenZipWritten = { committedZip = it }))
            } catch (cancelled: CancellationException) {
                // A ZIP cancelled after it took its name says it saved. Else, as としあき(仮) says it: what was saved
                // before the cancel stays, and is counted (L74).
                committedZip?.let { show(it) }
                    ?: run { messages.tell(com.valoser.futacha.shared.ui.toshiaki.toshiakiThreadSaveCancellationMessage(savedSoFar)) }
                throw cancelled
            }
            catch (failure: Exception) { messages.tell(failure.message ?: "保存できませんでした") }
        }
    }
    if (job == null && message == null) FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss, title = { Text("保存形式") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) { FutachaPageSaveMode.entries.forEach { mode -> TextButton(onClick = {
            destination { location -> if (job?.isActive != true) job = lastingWork.asScope.launchAlwaysCleaning(cleanUp = { job = null }) {
                // The message of a save whose record was written (indexed where no cancel cuts it short).
                var committed: String? = null
                try {
                    val ran = runProtectedThreadSave(title, saver.saveProgress, ended = { result ->
                        result.fold({ com.valoser.futacha.shared.service.ProtectedSaveEnd.of(it) }, { com.valoser.futacha.shared.service.ProtectedSaveEnd.NOT_SAVED })
                    }) {
                        saver.saveThread(page.threadId, boardKey, boardName, boardUrl, title, page.expiresAtLabel,
                            page.postsForFutachaSave(mode), isTruncated = page.isTruncated,
                            truncationReason = page.truncationReason, baseSaveLocation = location,
                            baseDirectory = MANUAL_SAVE_DIRECTORY, writeMetadata = true,
                            rawHtmlOptions = RawHtmlSaveOptions(enable = true, stripExternalResources = true),
                            limits = ThreadSaveLimits(
                                maxMediaItems = if (mode == FutachaPageSaveMode.HTML) 0 else ThreadSaveService.DEFAULT_MAX_MEDIA_ITEMS,
                                downloadFullMedia = mode == FutachaPageSaveMode.ALL
                            ),
                            storageOptions = buildManualThreadSaveStorageOptions(fs, boardKey, page.threadId, location),
                            whenWritten = { committed = completeCompatThreadSave(it, fs, location) })
                    }
                    messages.tell(when (ran) {
                        is com.valoser.futacha.shared.service.ProtectedThreadSave.Ran -> ran.answer.fold({ committed ?: completeCompatThreadSave(it, fs, location) }, { it.message ?: "保存できませんでした" })
                        is com.valoser.futacha.shared.service.ProtectedThreadSave.AnotherSaveRunning -> ran.message
                    })
                } catch (cancelled: CancellationException) {
                    // The wording of としあき(仮) (L74); a save cancelled after its record was written says it saved.
                    messages.tell(committed ?: com.valoser.futacha.shared.ui.toshiaki.toshiakiThreadSaveCancellationMessage()); throw cancelled
                }
                catch (failure: Exception) { messages.tell(failure.message ?: "保存できませんでした") }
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
