@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Share
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavePhase
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.service.ImageZipSaveService
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.service.MediaSaveDestinationException
import com.valoser.futacha.shared.repository.buildCompatManualImageFolderName
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.MEDIA_BATCH_CONCURRENCY
import com.valoser.futacha.shared.util.mapFolderSaveBounded
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope

internal fun saveToshiakiGalleryPostNow(
    post: ClassicPostSnapshot, selectedLocation: SaveLocation?,
    batchSaveJobRef: StateRef<Job?>,
    fileSystem: FileSystem?,
    mediaSaver: SingleMediaSaveService?,
    messageRef: StateRef<String?>,
    messageState: ToshiakiResultMessageState,
    onSaveNotice: (String) -> Unit,
    saveCoroutineScope: com.valoser.futacha.shared.ui.LastingWork,
    savingMediaKeyRef: StateRef<String?>,
    scope: CoroutineScope,
    screenPresent: BooleanArray,
    tab: ClassicTab,
) {
    var batchSaveJob by batchSaveJobRef
    var message by messageRef
    var savingMediaKey by savingMediaKeyRef

    if (savingMediaKey != null || batchSaveJob != null) return
    val saver = mediaSaver
    if (saver == null) {
        message = "保存機能を初期化できませんでした"
        return
    }
    val mediaUrl = resolveCompatViewerMediaUrl(post)
    if (mediaUrl == null) {
        message = "保存するメディアがありません"
        return
    }
    // Claim the guard before the coroutine is dispatched, so a second tap
    // in the same frame cannot start another save (E-13).
    savingMediaKey = toshiakiMediaIdentity(post)
    saveCoroutineScope.asScope.launchCompatScreenAction("CompatGallerySave", { failure ->
        val text = failure.toCompatUserMessage("メディアを保存できませんでした")
        if (screenPresent[0]) message = text else onSaveNotice(text)
    }) {
        try {
            val result = saver.saveMedia(
                mediaUrl,
                tab.boardKey,
                tab.threadNo,
                baseSaveLocation = selectedLocation,
                storageDirectoryOverride = "",
                useTypeSubdirectory = false,
                whenWritten = {}
            )
            val text = result.fold(
                onSuccess = { toshiakiMediaSaveCompletionMessage(it, requireNotNull(fileSystem), selectedLocation) },
                onFailure = { it.toCompatUserMessage("メディアを保存できませんでした") }
            )
            if (screenPresent[0]) {
                message = text
                result.getOrNull()?.let { messageState.attach(ToshiakiSaveResultAction.Share(it, selectedLocation)) }
            } else onSaveNotice(text)
        } finally {
            savingMediaKey = null
        }
    }

}

/** Starts the save on work that outlives the screen. Its block is marked, so Lint keeps the saves inside it. */
internal fun interface ToshiakiGalleryLastingLaunch {
    fun launch(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Job
}

internal fun startToshiakiGalleryBatchSave(
    targets: List<ClassicPostSnapshot>, format: ToshiakiGalleryBatchSaveFormat, isRetry: Boolean, selectedLocation: SaveLocation?,
    attachBatchRetry: (ToshiakiGalleryBatchSaveFormat, Set<String>) -> Unit,
    batchProtectionProgress: MutableStateFlow<SaveProgress?>,
    batchRetryAttemptRef: StateRef<Int>,
    batchSaveCancelRequestedRef: StateRef<Boolean>,
    batchSaveFormatDialogRef: StateRef<Boolean>,
    batchSaveJobRef: StateRef<Job?>,
    fileSystem: FileSystem?,
    launchLastingAction: ToshiakiGalleryLastingLaunch,
    mediaSaver: SingleMediaSaveService?,
    mediaZipSaver: ImageZipSaveService?,
    messageRef: StateRef<String?>,
    saveModeRef: StateRef<Boolean>,
    savingMediaKeyRef: StateRef<String?>,
    selectedMediaKeysRef: StateRef<Set<String>>,
    tab: ClassicTab,
) {
    var batchRetryAttempt by batchRetryAttemptRef
    var batchSaveCancelRequested by batchSaveCancelRequestedRef
    var batchSaveFormatDialog by batchSaveFormatDialogRef
    var batchSaveJob by batchSaveJobRef
    var message by messageRef
    var saveMode by saveModeRef
    var savingMediaKey by savingMediaKeyRef
    var selectedMediaKeys by selectedMediaKeysRef

    if (targets.isEmpty() || batchSaveJob != null || savingMediaKey != null) return
    val targetByUrl = targets.mapNotNull { post ->
        resolveCompatViewerMediaUrl(post)?.let { it to post }
    }.distinctBy { it.first }
    if (targetByUrl.isEmpty()) {
        message = "保存するメディアがありません"
        return
    }
    val postOf = com.valoser.futacha.shared.ui.board.compatMediaPostLabels(targetByUrl.map { it.second })
    batchSaveFormatDialog = false
    batchSaveCancelRequested = false
    if (!isRetry) batchRetryAttempt = 0 else batchRetryAttempt += 1
    batchSaveJob = launchLastingAction.launch {
        val failedUrls = mutableSetOf<String>()
        var succeeded = 0
        var committedZip: com.valoser.futacha.shared.service.ImageZipSaveResult? = null
        try {
            val ran = com.valoser.futacha.shared.service.runProtectedThreadSave(tab.title, batchProtectionProgress, ended = {
                com.valoser.futacha.shared.service.ProtectedSaveEnd.of(succeeded, failedUrls.size)
            }) {
                when (format) {
                    ToshiakiGalleryBatchSaveFormat.ZIP -> {
                        val saver = mediaZipSaver ?: error("ZIP保存機能を初期化できませんでした")
                        val result = saver.save(
                            mediaUrls = targetByUrl.map { it.first },
                            boardId = tab.boardKey,
                            threadId = tab.threadNo,
                            baseSaveLocation = selectedLocation,
                            baseDirectory = MANUAL_SAVE_DIRECTORY,
                            // A selection must never replace the whole-thread
                            // ZIP (or an earlier selection) of the same thread.
                            fileNameSuffix = toshiakiSelectionZipFileSuffix(
                                Clock.System.now().toEpochMilliseconds(),
                                batchRetryAttempt.takeIf { isRetry }
                            ),
                            onProgress = { current, total, item, itemBytes, itemTotalBytes ->
                                batchProtectionProgress.value = SaveProgress(
                                    SavePhase.DOWNLOADING,
                                    current,
                                    total,
                                    item,
                                    itemBytes,
                                    itemTotalBytes
                                )
                            },
                            // A ZIP cancelled after it took its name says it saved (the cancel reads [committedZip]).
                            whenWritten = { committedZip = it }
                        ).getOrThrow()
                        succeeded = result.savedItems
                        failedUrls += result.failedUrls
                        message = buildCompatGalleryBatchSaveMessage(format, succeeded, failedUrls.size)
                    }
                    ToshiakiGalleryBatchSaveFormat.FOLDER -> {
                        val saver = mediaSaver ?: error("保存機能を初期化できませんでした")
                        val folder = buildCompatManualImageFolderName(
                            boardName = tab.boardName,
                            title = tab.title,
                            threadId = tab.threadNo
                        )
                        val outputNames = toshiakiBatchOutputFileNames(targetByUrl.map { it.first })
                        val done = java.util.concurrent.atomic.AtomicInteger(0)
                        val urls = targetByUrl.map { it.first }
                        // Up to MEDIA_BATCH_CONCURRENCY files at once (R-1a); counts are taken in list order after.
                        val results = withContext(requireNotNull(fileSystem).saveBatchContext()) {
                            urls.mapFolderSaveBounded(MEDIA_BATCH_CONCURRENCY, succeeded = { it.isSuccess }) { _, url ->
                                val item = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
                                batchProtectionProgress.value = SaveProgress(SavePhase.DOWNLOADING, done.get(), urls.size, item)
                                saver.saveMedia(
                                    url,
                                    tab.boardKey,
                                    tab.threadNo,
                                    baseSaveLocation = selectedLocation,
                                    baseDirectory = MANUAL_SAVE_DIRECTORY,
                                    storageDirectoryOverride = folder,
                                    useTypeSubdirectory = false,
                                    outputFileNameOverride = outputNames[url],
                                    lockPerFile = true,
                                    skipIfAlreadySaved = true,
                                    // Counted as the file takes its name: a cancel just after still counts it.
                                    whenWritten = { synchronized(done) { succeeded += 1 } },
                                    onProgress = { itemBytes, itemTotalBytes ->
                                        batchProtectionProgress.value = SaveProgress(
                                            SavePhase.DOWNLOADING,
                                            done.get(),
                                            urls.size,
                                            item,
                                            itemBytes,
                                            itemTotalBytes
                                        )
                                    }
                                ).also { result ->
                                    result.exceptionOrNull()?.let { if (it is MediaSaveDestinationException) throw it }
                                    // A file already there was not written now, so no notice counted it.
                                    if (result.getOrNull()?.alreadySaved == true) synchronized(done) { succeeded += 1 }
                                    batchProtectionProgress.value = SaveProgress(SavePhase.DOWNLOADING, done.incrementAndGet(), urls.size, item)
                                }
                            }
                        }
                        results.forEachIndexed { index, result ->
                            if (result.isFailure) failedUrls += urls[index]
                        }
                        message = buildCompatGalleryBatchSaveMessage(format, succeeded, failedUrls.size) +
                            com.valoser.futacha.shared.ui.board.compatAlreadySavedNote(
                                results.count { it.getOrNull()?.alreadySaved == true }
                            )
                    }
                }
            }
            when (ran) {
                is com.valoser.futacha.shared.service.ProtectedThreadSave.Ran -> Unit
                // Nothing was saved or failed while another save runs: told so, with no "失敗分を再試行"; the selection
                // stays for a later try (L142).
                is com.valoser.futacha.shared.service.ProtectedThreadSave.AnotherSaveRunning -> {
                    message = ran.message
                    return@launch
                }
            }
            // R-1c: name the media that failed, next to 「失敗分を再試行」.
            message = message.orEmpty() +
                com.valoser.futacha.shared.ui.board.compatFailedMediaListNote(targetByUrl.map { it.first }.filter { it in failedUrls }, postOf) +
                "\n保存先: " + manualSaveDestinationLabel(requireNotNull(fileSystem), selectedLocation)
            val failedMediaKeys = targetByUrl.asSequence()
                .filter { it.first in failedUrls }
                .map { toshiakiMediaIdentity(it.second) }
                .toSet()
            attachBatchRetry(format, failedMediaKeys)
            if (failedMediaKeys.isEmpty()) {
                selectedMediaKeys = emptySet()
                saveMode = false
            }
        } catch (cancelled: CancellationException) {
            val zip = committedZip
            if (zip != null) {
                // The ZIP took its name before the cancel or the timeout: saved, said as a finished save says it.
                message = buildCompatGalleryBatchSaveMessage(format, zip.savedItems, zip.failedItems) +
                    com.valoser.futacha.shared.ui.board.compatFailedMediaListNote(zip.failedUrls, postOf) +
                    "\n保存先: " + manualSaveDestinationLabel(requireNotNull(fileSystem), selectedLocation)
                if (!cancelled.isCompatInternalTimeout()) throw cancelled
            } else if (cancelled.isCompatInternalTimeout()) {
                // An internal timeout is a failed save, not a user cancel.
                message = IllegalStateException(TOSHIAKI_ACTION_TIMEOUT_MESSAGE, cancelled)
                    .toCompatUserMessage("一括保存できませんでした")
                attachBatchRetry(format, targetByUrl.mapTo(mutableSetOf()) { toshiakiMediaIdentity(it.second) })
            } else {
                message = if (succeeded > 0) {
                    "キャンセルしました\n${succeeded}件のメディアをここまで保存しました"
                } else {
                    "キャンセルしました"
                }
                throw cancelled
            }
        } catch (failure: Throwable) {
            message = failure.toCompatUserMessage("一括保存できませんでした")
            attachBatchRetry(format, targetByUrl.mapTo(mutableSetOf()) { toshiakiMediaIdentity(it.second) })
        } finally {
            batchProtectionProgress.value = null
            batchSaveCancelRequested = false
            batchSaveJob = null
        }
    }

}

