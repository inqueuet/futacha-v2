@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.SavePhase
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.service.runProtectedThreadSave
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Saves one MHT file the way the other thread saves run: one user save at a time across all screens,
 * kept alive while the app is in the background, with its progress shown by the platform's
 * notification. A second save started meanwhile fails with "別の保存を実行中です".
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun FutaberMhtLibrary.saveProtected(
    request: FutaberMhtSaveRequest,
    fullImages: Boolean,
    nowMillis: Long,
    onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
): Result<FutaberMhtSaveResult> {
    val progress = MutableStateFlow<SaveProgress?>(null)
    // A failure of the protection or of a progress callback is a failed save too, not a throw out of a Result function.
    return com.valoser.futacha.shared.util.resultCatching {
        when (val ran = runProtectedThreadSave(request.title.ifBlank { "MHT" }, progress, ended = { result ->
            result.fold(
                { if (it.missingPictures > 0) com.valoser.futacha.shared.service.ProtectedSaveEnd.PARTLY else com.valoser.futacha.shared.service.ProtectedSaveEnd.SAVED },
                { com.valoser.futacha.shared.service.ProtectedSaveEnd.NOT_SAVED }
            )
        }) {
            save(request, fullImages, nowMillis) { done, total ->
                progress.value = SaveProgress(SavePhase.DOWNLOADING, done, total, "")
                onProgress(done, total)
            }
        }) {
            is com.valoser.futacha.shared.service.ProtectedThreadSave.Ran -> ran.answer
            is com.valoser.futacha.shared.service.ProtectedThreadSave.AnotherSaveRunning ->
                Result.failure(com.valoser.futacha.shared.service.ThreadSaveAlreadyRunningException())
        }
    }
}
