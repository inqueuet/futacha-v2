package com.valoser.futacha.shared.ui.picker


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
import com.valoser.futacha.shared.mode.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.util.*
import kotlinx.coroutines.*
import com.valoser.futacha.shared.media.video.VIDEO_EDIT_MAX_BYTES
import com.valoser.futacha.shared.media.video.VideoEditSource

internal data class VideoPickRequest(val fileSystem: FileSystem, val gate: MediaFeatureGate, val permit: MediaFeaturePermit)

internal class DeviceVideoPicker(val launch: (VideoPickRequest) -> Unit, val cancel: () -> Unit)

/** The picker owns the source until the suspending editor callback returns, including cancellation. */
@Composable
internal fun rememberDeviceVideoPicker(onSelected: suspend (VideoEditSource) -> Unit, onBusy: (Boolean) -> Unit, onError: (String) -> Unit): DeviceVideoPicker {
    val context = LocalContext.current
    val profileController by rememberUpdatedState(LocalExperienceProfileUiController.current)
    val scope = rememberCoroutineScope()
    val selected by rememberUpdatedState(onSelected)
    val busy by rememberUpdatedState(onBusy)
    val error by rememberUpdatedState(onError)
    var pending by remember { mutableStateOf<VideoPickRequest?>(null) }
    var cancelledPending by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<Job?>(null) }
    val launcher = rememberExperienceProfileActivityResultLauncher(ActivityResultContracts.OpenDocument()) { uri, session ->
        val request = pending
        val cancelled = cancelledPending
        pending = null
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
                    requireNotNull(runInterruptible { open(context.contentResolver, uri) }) { "動画を開けません" }.use { input ->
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
    return DeviceVideoPicker(launch = { request ->
        // An older picker remains pending across OFF/ON; never attribute its result to a newer permit.
        if (pending == null && active?.isActive != true && request.gate.isCurrent(request.permit)) {
            pending = request; cancelledPending = false; busy(true)
            try { launcher.launch(arrayOf("video/*")) }
            catch (failure: Exception) { pending = null; busy(false); error(failure.message ?: "動画を選択できません") }
        }
    }, cancel = { cancelledPending = true; active?.cancel(); busy(false) })
}
