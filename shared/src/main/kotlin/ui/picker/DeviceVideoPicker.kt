package com.valoser.futacha.shared.ui.picker

import androidx.compose.runtime.saveable.rememberSaveable


import com.valoser.futacha.shared.util.closeOffTheCallersThread
import com.valoser.futacha.shared.util.keepOpened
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

internal data class VideoPickRequest(val fileSystem: FileSystem, val gate: MediaFeatureGate, val permit: MediaFeaturePermit)

internal class DeviceVideoPicker(val launch: (MediaFeaturePermit) -> Unit, val cancel: () -> Unit)

/**
 * The picker owns the source until the suspending editor callback returns, including cancellation.
 *
 * The pick's permit is the launch's purpose, kept in saved state: a screen made again while the picker shows still
 * knows what it picks for, and one of an ended process (another gate) or a feature turned off meanwhile picks nothing.
 */
@Composable
internal fun rememberDeviceVideoPicker(
    fileSystem: FileSystem?,
    gate: MediaFeatureGate?,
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
    var active by remember { mutableStateOf<Job?>(null) }
    val launcher = rememberPurposeResultLauncher(ActivityResultContracts.OpenDocument()) { uri, session, purpose ->
        val cancelled = cancelledPending
        val pickGate = currentGate
        val pickFileSystem = currentFileSystem
        val permit = pickGate?.decode(purpose)
        val request = if (pickGate != null && pickFileSystem != null && permit != null) VideoPickRequest(pickFileSystem, pickGate, permit) else null
        if (request != null) active = scope.launch {
            var source: VideoEditSource? = null
            try {
                if (cancelled || uri == null || !request.gate.isCurrent(request.permit)) return@launch
                // One import at a time, so the caller waits for it to end; a cancel still stops the other app's query
                // and ends the read by closing the stream (OutsideDocuments).
                withContext(AppDispatchers.io) { com.valoser.futacha.shared.util.outsideWork {
                    var name = "video"
                    runInterruptible { query(context.contentResolver, uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)) { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameColumn >= 0) name = cursor.getString(nameColumn) ?: name
                            val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) require(cursor.getLong(sizeColumn) <= VIDEO_EDIT_MAX_BYTES) { "動画は1GB以内で選択してください" }
                        }
                    } }
                    requireNotNull(keepOpened<java.io.InputStream>(::closeOffTheCallersThread) { runInterruptible { open(context.contentResolver, uri)?.let(::keep) } }) { "動画を開けません" }.use { input ->
                        source = VideoEditSource.import(request.fileSystem, context.cacheDir.absolutePath, name,
                            object : FileReadSource {
                                override suspend fun read(bytes: ByteArray, offset: Int, length: Int) = runInterruptible { input.read(bytes, offset, length) }
                            }, request.gate, request.permit)
                    }
                }.getOrThrow() }
                ensureActive()
                if (!isExperienceProfileSessionCurrent(session, profileController)) return@launch
                source?.let { it.checkActive(); busy(false); selected(it) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (request.gate.isCurrent(request.permit) && isExperienceProfileSessionCurrent(session, profileController)) error(failure.message ?: "動画を開けませんでした") }
            finally { try { source?.close() } finally { busy(false) } }
        }
        else busy(false)
    }
    return DeviceVideoPicker(launch = launch@{ permit ->
        val launchGate = currentGate ?: return@launch
        // An older picker remains pending across OFF/ON; never attribute its result to a newer permit.
        if (!launcher.waiting && active?.isActive != true && launchGate.isCurrent(permit)) {
            cancelledPending = false; busy(true)
            try {
                when (launcher.launch(arrayOf("video/*"), purpose = launchGate.encode(permit))) {
                    ResultLaunch.STARTED -> Unit
                    ResultLaunch.ALREADY_WAITING -> busy(false)
                }
            } catch (failure: Exception) { busy(false); error(failure.message ?: "動画を選択できません") }
        }
    }, cancel = { cancelledPending = true; active?.cancel(); busy(false) })
}
