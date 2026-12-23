@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.picker

import com.valoser.futacha.shared.util.cleanUpBestEffort
import androidx.compose.runtime.saveable.rememberSaveable


import androidx.compose.runtime.Composable
import com.valoser.futacha.shared.media.MediaFeatureGate
import com.valoser.futacha.shared.media.MediaFeaturePermit
import com.valoser.futacha.shared.util.FileSystem
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.mode.LocalExperienceProfileUiController
import com.valoser.futacha.shared.mode.isExperienceProfileSessionCurrent
import com.valoser.futacha.shared.mode.ResultLaunch
import com.valoser.futacha.shared.mode.rememberPurposeResultLauncher
import com.valoser.futacha.shared.util.*
import kotlinx.coroutines.*
import com.valoser.futacha.shared.media.video.VIDEO_EDIT_MAX_BYTES
import com.valoser.futacha.shared.media.video.VideoEditSource

private const val VIDEO_NOT_TAKEN_MESSAGE = "動画の編集の設定が変わったため、選んだ動画を開きませんでした。もう一度選んでください。"

internal data class VideoPickRequest(val fileSystem: FileSystem, val gate: MediaFeatureGate, val permit: MediaFeaturePermit)

internal class DeviceVideoPicker(val launch: (MediaFeaturePermit) -> Unit, val cancel: () -> Unit)

/** What the provider tells of a picked video: its name, and its size when it tells one. */
private class PickedVideoFacts(val name: String, val bytes: Long?)

private suspend fun pickedVideoFacts(resolver: android.content.ContentResolver, uri: android.net.Uri): Result<PickedVideoFacts> =
    outsideCall(OUTSIDE_QUESTION_WAIT) {
        var name = "video"
        var bytes: Long? = null
        runInterruptible {
            query(resolver, uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)) { cursor ->
                if (cursor.moveToFirst()) {
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameColumn >= 0) name = cursor.getString(nameColumn) ?: name
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) bytes = cursor.getLong(sizeColumn).takeIf { it > 0 }
                }
            }
        }
        require((bytes ?: 0L) <= VIDEO_EDIT_MAX_BYTES) { "動画は1GB以内で選択してください" }
        PickedVideoFacts(name, bytes)
    }

/**
 * The picker owns the source until the suspending editor callback returns, including cancellation.
 *
 * The pick's permit is the launch's purpose, kept in saved state: a screen made again while the picker shows still
 * knows what it picks for, also after the process ended behind it; a feature turned off meanwhile takes nothing and says so.
 */
@Composable
internal fun rememberDeviceVideoPicker(
    fileSystem: FileSystem?,
    gate: MediaFeatureGate?,
    /** Takes the source over with its closing, however this ends. */
    onSelected: suspend (VideoEditSource) -> Unit,
    onBusy: (Boolean) -> Unit,
    onError: (String) -> Unit,
): DeviceVideoPicker {
    val context = LocalContext.current
    val profileController by rememberUpdatedState(LocalExperienceProfileUiController.current)
    val scope = rememberCoroutineScope()
    val selected by rememberUpdatedState(onSelected)
    val busy by rememberUpdatedState(onBusy)
    val error by rememberUpdatedState(onError)
    val currentFileSystem by rememberUpdatedState(fileSystem)
    val currentGate by rememberUpdatedState(gate)
    var cancelledPending by rememberSaveable { mutableStateOf(false) }
    val current = remember(scope) { PickedImport(scope) { busy(it) } }
    val launcher = rememberPurposeResultLauncher(ActivityResultContracts.OpenDocument()) { uri, session, purpose ->
        val cancelled = cancelledPending
        val pickGate = currentGate
        val pickFileSystem = currentFileSystem
        if (cancelled || uri == null) { busy(false); return@rememberPurposeResultLauncher }
        if (pickGate == null || pickFileSystem == null) { busy(false); error(VIDEO_NOT_TAKEN_MESSAGE); return@rememberPurposeResultLauncher }
        current.start {
            var source: VideoEditSource? = null
            // A process that ended behind the picker made a new gate: the video is still what the person chose.
            val permit = pickGate.permitForPicked(purpose, com.valoser.futacha.shared.media.MediaFeature.VIDEO_EDITOR)
            if (permit == null) { error(VIDEO_NOT_TAKEN_MESSAGE); return@start }
            val request = VideoPickRequest(pickFileSystem, pickGate, permit)
            try {
                val facts = pickedVideoFacts(context.contentResolver, uri).getOrThrow()
                // Read on a worker the import does not wait for: stopping it ends it at once also while the other app
                // does not answer (OutsideDocuments).
                val _ = outsideRead({ open(context.contentResolver, uri) }) { document ->
                    source = VideoEditSource.import(request.fileSystem, context.cacheDir.absolutePath, facts.name, document,
                        request.gate, request.permit, facts.bytes)
                }.getOrThrow()
                currentCoroutineContext().ensureActive()
                if (!isExperienceProfileSessionCurrent(session, profileController)) return@start
                source?.let { taken ->
                    taken.checkActive(); busy(false)
                    source = null // the receiver's from here: it closes it, or leaves it kept for the next screen
                    selected(taken)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (request.gate.isCurrent(request.permit) && isExperienceProfileSessionCurrent(session, profileController)) error(failure.message ?: "動画を開けませんでした") }
            finally { cleanUpBestEffort("the picked video") { source?.close() } }
        }
    }
    return DeviceVideoPicker(launch = launch@{ permit ->
        val launchGate = currentGate ?: return@launch
        // An older picker remains pending across OFF/ON; never attribute its result to a newer permit.
        if (!launcher.waiting && !current.isRunning && launchGate.isCurrent(permit)) {
            cancelledPending = false; busy(true)
            try {
                when (launcher.launch(arrayOf("video/*"), purpose = launchGate.encode(permit))) {
                    ResultLaunch.STARTED -> Unit
                    ResultLaunch.ALREADY_WAITING -> busy(false)
                }
            } catch (failure: Exception) { busy(false); error(failure.message ?: "動画を選択できません") }
        }
    }, cancel = { cancelledPending = true; current.cancel() })
}
