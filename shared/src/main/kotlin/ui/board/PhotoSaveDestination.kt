package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.*
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Column
import com.valoser.futacha.shared.util.*
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.service.SavedMediaType
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.*
import kotlin.uuid.Uuid
import com.valoser.futacha.shared.ui.picker.photoLibrarySaveAvailable
import com.valoser.futacha.shared.ui.picker.requestPhotoLibraryAddPermission
import com.valoser.futacha.shared.ui.picker.saveFileToPhotoLibrary
import com.valoser.futacha.shared.util.launchAlwaysCleaning

/** A shared destination choice for both modes; Files remains the normal Android action. */
@Composable
internal fun rememberPhotoSaveDestination(
    httpClient: FutachaHttp?, fileSystem: FileSystem?,
    /** Where the save runs; a longer-lived scope keeps it (and its result) when the screen closes. */
    saveScope: CoroutineScope? = null,
    onMessage: (String) -> Unit
): (String, () -> Unit) -> Unit {
    val screenScope = rememberCoroutineScope()
    val scope = saveScope ?: screenScope
    val message by rememberUpdatedState(onMessage)
    var pending by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var saving by remember { mutableStateOf(false) }
    pending?.let { target -> FutachaAppLockAwareWindow {
        AlertDialog(
            onDismissRequest = { if (!saving) pending = null },
            title = { Text("保存先") },
            text = { Column {
                TextButton(enabled = !saving, onClick = { pending = null; target.second() }) { Text("ファイルに保存") }
                TextButton(enabled = !saving && httpClient != null && fileSystem != null, onClick = {
                    saving = true
                    scope.launchAlwaysCleaning(cleanUp = { saving = false; pending = null }) {
                        try {
                            saveMediaToPhotos(target.first, checkNotNull(httpClient), checkNotNull(fileSystem))
                            message("写真に保存しました")
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { message(e.message ?: "写真に保存できませんでした") }
                    }
                }) { Text(if (saving) "保存中…" else "写真に保存") }
            } },
            confirmButton = { TextButton(enabled = !saving, onClick = { pending = null }) { Text("閉じる") } }
        )
    } }
    return { url, files ->
        if (!photoLibrarySaveAvailable()) files()
        else if (!saving && pending == null) pending = url to files
    }
}

/** The app-private folder of the photo export's sessions, one folder each. */
internal const val PHOTO_EXPORT_ROOT = "photo_export"

/**
 * Saves [url] to the gallery through a session folder of its own under [PHOTO_EXPORT_ROOT], removed in `finally`. A
 * killed process never runs that `finally`, so the first export of the next process removes what it left ([sessions]).
 */
internal suspend fun saveMediaToPhotos(
    url: String, client: FutachaHttp, fs: FileSystem,
    requestPermission: suspend () -> Unit = ::requestPhotoLibraryAddPermission,
    saveFile: suspend (String, Boolean) -> Unit = ::saveFileToPhotoLibrary,
    sessions: AbandonedSessions = AbandonedSessions.photoExports,
) {
    requestPermission()
    val temporaryDirectory = sessions.beforeFirstSession(fs, PHOTO_EXPORT_ROOT) { "$PHOTO_EXPORT_ROOT/${Uuid.random()}" }
    try {
        val saved = SingleMediaSaveService(client, fs).saveMedia(
            url, "photos", "export", baseDirectory = temporaryDirectory,
            outputFileNameOverride = if (com.valoser.futacha.shared.util.isTutorialImageUrl(url)) "tutorial.png" else null
        ).getOrThrow()
        val path = fs.resolveSavedFile(SaveLocation.Path(temporaryDirectory), saved.relativePath).getOrThrow()
        // The gallery copy (MediaStore insert) reads the file; finish it even if the screen closes, then delete it.
        withContext(NonCancellable) { saveFile(path, saved.mediaType == SavedMediaType.VIDEO) }
    } finally {
        withContext(NonCancellable + AppDispatchers.io) { fs.deleteRecursively(temporaryDirectory) }
            // Left for the first export of the next process.
            .onFailure { Logger.w("PhotoExport", "Could not remove a finished export: ${it.message}") }
    }
}
