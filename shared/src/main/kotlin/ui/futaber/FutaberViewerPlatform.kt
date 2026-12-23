package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.ui.rememberNewestCall
import android.annotation.SuppressLint
import com.valoser.futacha.shared.util.BoundedSavedNullableText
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.mode.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.SavedFileSource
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
    // The write goes on when the viewer closes: cut short, it left the chosen document empty and told nobody.
    val scope = com.valoser.futacha.shared.ui.rememberLastingWork()
    // A function cannot be kept in saved state: a screen made again tells onRestoredDone instead (the rule's one
    // exception, named in ResultWaitArchitectureTest).
    val pendingDone = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val restoredDone by rememberUpdatedState(onRestoredDone)
    // The file waiting for the picker is the launch's purpose, kept with the launcher's saved state.
    val launcher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri?, _, path ->
        val done = pendingDone[0] ?: restoredDone
        pendingDone[0] = null
        if (uri == null || path == null) return@rememberPurposeResultLauncher
        scope.launch {
            val ok = try {
                withContext(Dispatchers.IO) { writeChosenDocument(context, uri, SavedFileSource.of(path)) }.getOrThrow()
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
    return rememberNewestCall { path, fileName, onDone ->
        try {
            // What is asked is recorded only once the picker started: a refused launch keeps the one waited for.
            when (launcher.launch(fileName, purpose = path)) {
                com.valoser.futacha.shared.mode.ResultLaunch.STARTED -> pendingDone[0] = onDone
                com.valoser.futacha.shared.mode.ResultLaunch.ALREADY_WAITING -> onDone(false)
            }
        } catch (error: Exception) {
            Logger.e(FUTABER_VIEWER_PLATFORM_TAG, "Failed to open the document creator", error)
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
        // Meant (the reference app's 縦固定, a setting the person turns on). Android 16 ignores it on large screens and
        // foldables; how the viewer looks then is checked on those emulators (stage 10 of the 2026-12-15 plan).
        @SuppressLint("SourceLockedOrientationActivity")
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { activity.requestedOrientation = previous }
    }
}

private tailrec fun Context.findViewerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findViewerActivity()
    else -> null
}
