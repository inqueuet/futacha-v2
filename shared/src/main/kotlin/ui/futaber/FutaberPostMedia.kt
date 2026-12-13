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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picked by rememberUpdatedState(onPicked)
    val finished by rememberUpdatedState(onFinished)
    val failed by rememberUpdatedState(onError)
    // The newest pick's read only: opening the picker again cancels the read still under way, so an earlier, slower
    // photo is never handed on after a later pick (nor its end taken for the later pick's).
    val reads = androidx.compose.runtime.remember(scope) { com.valoser.futacha.shared.util.LatestPickedRead(scope) }
    val launcher = rememberExperienceProfileActivityResultLauncher(ActivityResultContracts.PickVisualMedia()) { uri: Uri?, _ ->
        if (uri == null) {
            finished()
            return@rememberExperienceProfileActivityResultLauncher
        }
        reads.start { isLatest ->
            try {
                val image = withContext(Dispatchers.IO) { readImageDataFromUri(context, uri, maxBytes) }
                if (isLatest()) { if (image != null) picked(image) else failed(FUTABER_PHOTO_PICKER_FAILED_MESSAGE) }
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
    return {
        reads.cancel()
        try {
            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (error: Exception) {
            Logger.e(FUTABER_MEDIA_TAG, "Failed to open the photo picker", error)
            failed(FUTABER_PHOTO_PICKER_FAILED_MESSAGE)
            finished()
        }
    }
}
