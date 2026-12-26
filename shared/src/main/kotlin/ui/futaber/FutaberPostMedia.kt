package com.valoser.futacha.shared.ui.futaber


import com.valoser.futacha.shared.ui.rememberNewestCall
import androidx.compose.runtime.Composable
import com.valoser.futacha.shared.util.ImageData
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.mode.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.ui.picker.readImageDataFromUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * L-B8 (M37): the camera menu's OS photo picker. Plan §4.2: 「最近の画像」 is the OS photo picker as 「ライブラリ」 is (no
 * permission to read the photo library: Android's Photo Picker, iOS's PHPicker). Nothing is sent: the picture goes to the
 * attachment as a picked file does (the board's rules, the location data stripped). The menu's 「カメラ」 was taken out
 * (2026-11-04, the user's decision: it was never seen taking a picture in futaber), so the app uses no camera.
 */

/** The message of the photo picker. */
internal const val FUTABER_PHOTO_PICKER_FAILED_MESSAGE = "写真を読み込めませんでした"

private const val FUTABER_MEDIA_TAG = "FutaberPostMedia"

/**
 * The writing's photo picker: the change of the attachment is asked for as the picker opens, the photo is read as that
 * change (counted in [com.valoser.futacha.shared.ui.picker.PostFormWork.isWorking]), and [onPicked] runs inside it with
 * its request. A change asked for since (a file, a paste, a removal) drops the photo.
 */
@Composable
internal fun rememberFutaberPostPhotoPicker(
    work: com.valoser.futacha.shared.ui.picker.PostFormWork,
    maxBytes: Long,
    onPicked: suspend (ImageData, AttachmentRequest) -> Unit,
    onFinished: () -> Unit,
    onError: (String) -> Unit
): () -> Unit {
    val picked by rememberUpdatedState(onPicked)
    val picker = rememberFutaberPurposePhotoPicker(maxBytes, { image, purpose ->
        work.request(purpose, lost = {})?.let { request -> picked(image, request) }
    }, onFinished, onError, work = work)
    return androidx.compose.runtime.remember(picker, work) { { picker { work.purpose(work.ask(), com.valoser.futacha.shared.ui.picker.PickAfterTheAppEnded.TAKE) } } }
}

@Composable
internal fun rememberFutaberPurposePhotoPicker(
    maxBytes: Long,
    onPicked: suspend (ImageData, purpose: String?) -> Unit,
    onFinished: () -> Unit,
    onError: (String) -> Unit,
    /** A post form's picker: the read runs as the change its purpose names, and is counted while it runs. */
    work: com.valoser.futacha.shared.ui.picker.PostFormWork? = null,
): (purpose: () -> String?) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picked by rememberUpdatedState(onPicked)
    val finished by rememberUpdatedState(onFinished)
    val failed by rememberUpdatedState(onError)
    // The newest pick's read only: opening the picker again cancels the read still under way, so an earlier, slower
    // photo is never handed on after a later pick (nor its end taken for the later pick's).
    val reads = androidx.compose.runtime.remember(scope) { com.valoser.futacha.shared.util.LatestPickedRead(scope) }
    val launcher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(ActivityResultContracts.PickVisualMedia()) { uri: Uri?, _, purpose ->
        if (uri == null) {
            finished()
            return@rememberPurposeResultLauncher
        }
        val read: suspend (isLatest: () -> Boolean) -> Unit = { isLatest ->
            try {
                val image = withContext(Dispatchers.IO) { readImageDataFromUri(context, uri, maxBytes) }
                if (isLatest()) { if (image != null) picked(image, purpose) else failed(FUTABER_PHOTO_PICKER_FAILED_MESSAGE) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Throwable) {
                Logger.e(FUTABER_MEDIA_TAG, "Failed to read the picked photo", error)
                if (isLatest()) failed(FUTABER_PHOTO_PICKER_FAILED_MESSAGE)
            } finally {
                if (isLatest()) finished()
            }
        }
        val form = work
        if (form == null) {
            val _ = reads.start(read)
        } else {
            // A request of another draft, or one a newer change replaced, reads nothing.
            val request = form.request(purpose) { failed(com.valoser.futacha.shared.ui.picker.POST_FORM_PICK_LOST) }
            if (request == null) finished()
            else if (form.start(scope, request) { read { form.isLatest(request) } } == null) finished()
        }
    }
    return rememberNewestCall pick@{ purpose ->
        // The picker shows already: its pick goes on, and no purpose is asked for (it could make that pick stale).
        if (launcher.waiting) return@pick
        try {
            when (launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly), purpose())) {
                // The read of an earlier pick stops once the new picker shows (no result comes in between).
                com.valoser.futacha.shared.mode.ResultLaunch.STARTED -> reads.cancel()
                // The picker shows already: its pick goes on.
                com.valoser.futacha.shared.mode.ResultLaunch.ALREADY_WAITING -> Unit
            }
        } catch (error: Exception) {
            Logger.e(FUTABER_MEDIA_TAG, "Failed to open the photo picker", error)
            failed(FUTABER_PHOTO_PICKER_FAILED_MESSAGE)
            finished()
        }
    }
}
