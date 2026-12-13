package com.valoser.futacha.shared.ui.futaber

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.mode.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.writeChosenDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FUTABER_VIEWER_PLATFORM_TAG = "FutaberViewerPlatform"

/**
 * Android's document creator (ACTION_CREATE_DOCUMENT): the picker the storage providers answer to; the saved file is copied to the chosen document.
 * The file waiting for the picker is kept with the instance state (A15): after the activity is made again while the picker
 * is open, the restored launcher still copies it and tells [onRestoredDone], since the first caller's onDone went with
 * the old composition. The write is [writeChosenDocument]: the source is opened first; after a write that fails, is
 * cancelled or is killed, the document is never written again, and its earlier content is rescued to Downloads unless
 * it is still there whole. No document is ever deleted.
 */
@Composable
internal fun rememberFutaberFileExporter(
    onRestoredDone: (Boolean) -> Unit = {}
): (path: String, fileName: String, onDone: (Boolean) -> Unit) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDone = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val restoredDone by rememberUpdatedState(onRestoredDone)
    val launcher = rememberExperienceProfileActivityResultLauncher(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri?, _ ->
        val path = pendingPath
        val done = pendingDone[0] ?: restoredDone
        pendingPath = null
        pendingDone[0] = null
        if (uri == null || path == null) return@rememberExperienceProfileActivityResultLauncher
        scope.launch {
            val ok = try {
                withContext(Dispatchers.IO) { writeChosenDocument(context, uri, path) }.getOrThrow()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.e(FUTABER_VIEWER_PLATFORM_TAG, "Failed to write the exported picture", error)
                false
            }
            done(ok)
        }
    }
    return { path, fileName, onDone ->
        pendingPath = path
        pendingDone[0] = onDone
        try {
            launcher.launch(fileName)
        } catch (error: Exception) {
            Logger.e(FUTABER_VIEWER_PLATFORM_TAG, "Failed to open the document creator", error)
            pendingPath = null
            pendingDone[0] = null
            onDone(false)
        }
    }
}

/**
 * C28: holds the picture list and the viewer upright while this is in the composition and [portrait] is true (Android's
 * requested orientation; iOS's host is told through a notification), and gives the orientation back when it leaves.
 */
@Composable
internal fun ApplyFutaberViewerOrientation(portrait: Boolean) {
    val activity = LocalContext.current.findViewerActivity()
    DisposableEffect(activity, portrait) {
        if (activity == null || !portrait) return@DisposableEffect onDispose { }
        val previous = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { activity.requestedOrientation = previous }
    }
}

private tailrec fun Context.findViewerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findViewerActivity()
    else -> null
}
