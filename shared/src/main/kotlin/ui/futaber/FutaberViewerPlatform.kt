package com.valoser.futacha.shared.ui.futaber

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.DocumentsContract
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val FUTABER_VIEWER_PLATFORM_TAG = "FutaberViewerPlatform"

/**
 * Android's document creator (ACTION_CREATE_DOCUMENT): the picker the storage providers answer to; the saved file is copied to the chosen document.
 * The file waiting for the picker is kept with the instance state (A15): after the activity is made again while the picker
 * is open, the restored launcher still copies it and tells [onRestoredDone], since the first caller's onDone went with
 * the old composition. A document that could not be written is deleted, not left empty in the provider.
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
            // Some file managers hand back a document that is there (the person picked it to replace): that one is the
            // person's own and is never deleted when the copy fails (only a new, empty one the picker made is).
            val madeByThePicker = withContext(Dispatchers.IO) { futaberExportDocumentSize(context, uri) == 0L }
            val ok = try {
                withContext(Dispatchers.IO) {
                    // "wt" empties the document first ("w" may leave the end of a longer earlier file); a provider
                    // that does not know "wt" gets "w".
                    val out = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                        ?: context.contentResolver.openOutputStream(uri, "w") ?: error("no output")
                    out.use { sink -> File(path).inputStream().use { it.copyTo(sink) } }
                }
                true
            } catch (cancelled: CancellationException) {
                if (madeByThePicker) withContext(NonCancellable + Dispatchers.IO) { deleteFutaberExportDocument(context, uri) }
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_VIEWER_PLATFORM_TAG, "Failed to write the exported picture", error)
                if (madeByThePicker) withContext(Dispatchers.IO) { deleteFutaberExportDocument(context, uri) }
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

/** The document's size as its provider tells it, or null when it does not (then it is treated as the person's own). */
internal fun futaberExportDocumentSize(context: Context, uri: Uri): Long? = try {
    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
    }
} catch (error: Exception) {
    Logger.w(FUTABER_VIEWER_PLATFORM_TAG, "Could not ask the document's size: ${error.javaClass.simpleName}")
    null
}

/** Removes a document the picker made but the copy could not fill; a provider that cannot delete keeps it. */
internal fun deleteFutaberExportDocument(context: Context, uri: Uri) {
    try {
        DocumentsContract.deleteDocument(context.contentResolver, uri)
    } catch (error: Exception) {
        Logger.w(FUTABER_VIEWER_PLATFORM_TAG, "Could not delete the unwritten document: ${error.javaClass.simpleName}")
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
