package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavePhase
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.service.MediaSaveDestinationException
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.service.runProtectedThreadSave
import com.valoser.futacha.shared.ui.board.compatAlreadySavedNote
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/**
 * The result of the gallery's selection save: how many were saved, and the addresses that were not (refused, or not
 * reached when the save stopped early), which stay selected for another try. [error] explains why it stopped early.
 */
internal data class FtutterBatchSaveResult(val saved: Int, val unsaved: List<String>, val error: String? = null,
    /** Of [saved], how many an earlier save had put there, still holding what it wrote; not downloaded again. */
    val alreadySaved: Int = 0) {
    val failed: Int get() = unsaved.size
}

internal fun ftutterBatchSaveMessage(result: FtutterBatchSaveResult): String = when {
    result.error != null -> if (result.saved > 0) "${result.error}（${result.saved}個は保存しました）" else result.error
    result.failed > 0 -> "${result.saved}個のファイルを保存しました（${result.failed}個は保存できませんでした）" + compatAlreadySavedNote(result.alreadySaved)
    else -> "${result.saved}個のファイルを保存しました" + compatAlreadySavedNote(result.alreadySaved)
}

/**
 * Saves the gallery selection into the destination's root, one file after another, with the other modes'
 * safeguards (L140): one save at a time with the platform protection (foreground service / background task)
 * and its cancel action, one shared SAF index, and a stop with the reason when the destination is lost.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun ftutterSaveMediaBatch(
    service: SingleMediaSaveService,
    fileSystem: FileSystem,
    urls: List<String>,
    boardKey: String,
    threadKey: String,
    location: SaveLocation?,
    title: String,
    onProgress: (done: Int) -> Unit
): FtutterBatchSaveResult {
    val saved = mutableSetOf<String>()
    var failed = 0
    var alreadySaved = 0
    fun ended(error: String? = null) = FtutterBatchSaveResult(saved.size, urls.filterNot { it in saved }, error, alreadySaved)
    val progress = MutableStateFlow<SaveProgress?>(SaveProgress(SavePhase.DOWNLOADING, 0, urls.size, title))
    return try {
        val ran = runProtectedThreadSave(title, progress, ended = {
            com.valoser.futacha.shared.service.ProtectedSaveEnd.of(saved.size, failed)
        }) {
            withContext(fileSystem.saveBatchContext()) {
                urls.forEachIndexed { i, url ->
                    val _ = service.saveMedia(url, boardKey, threadKey, baseSaveLocation = location,
                        storageDirectoryOverride = "", useTypeSubdirectory = false, skipIfAlreadySaved = true, whenWritten = {}).fold(
                        onSuccess = { if (saved.add(url) && it.alreadySaved) alreadySaved++ },
                        onFailure = { if (it is MediaSaveDestinationException) throw it; failed++ }
                    )
                    progress.value = SaveProgress(SavePhase.DOWNLOADING, i + 1, urls.size, title)
                    onProgress(i + 1)
                }
            }
        }
        when (ran) {
            is com.valoser.futacha.shared.service.ProtectedThreadSave.Ran -> ended()
            is com.valoser.futacha.shared.service.ProtectedThreadSave.AnotherSaveRunning -> ended(ran.message)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (lost: MediaSaveDestinationException) {
        ended(lost.message)
    } catch (failure: Exception) {
        ended("保存できませんでした")
    }
}
