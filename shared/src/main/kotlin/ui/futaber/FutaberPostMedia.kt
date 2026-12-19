package com.valoser.futacha.shared.ui.futaber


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

/** Android's Photo Picker (no permission; on a device without it, androidx falls back to the document picker). */
@Composable
internal fun rememberFutaberPhotoPicker(
    maxBytes: Long,
    onPicked: (ImageData) -> Unit,
    onFinished: () -> Unit,
    onError: (String) -> Unit
): () -> Unit {
    val picked by rememberUpdatedState(onPicked)
    val picker = rememberFutaberPurposePhotoPicker(maxBytes, { image, _ -> picked(image) }, onFinished, onError)
    return androidx.compose.runtime.remember(picker) { { picker { null } } }
}

/**
 * [rememberFutaberPhotoPicker] whose pick carries a purpose, kept in saved state with the launch and given back with
 * the picture: a screen made again while the picker shows still knows what the picture is for. The returned function
 * takes the purpose as a function, asked only when the picker is really opened (not while one shows already).
 */
@Composable
internal fun rememberFutaberPurposePhotoPicker(
    maxBytes: Long,
    onPicked: (ImageData, purpose: String?) -> Unit,
    onFinished: () -> Unit,
    onError: (String) -> Unit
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
        reads.start { isLatest ->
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
    }
    return pick@{ purpose ->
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
