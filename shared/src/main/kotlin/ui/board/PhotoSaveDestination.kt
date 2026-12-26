package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import com.valoser.futacha.shared.ui.rememberNewestCall
import androidx.compose.runtime.*
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.picker.AndroidPhotoLibrary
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

/**
 * A shared destination choice for the four modes: asks each time, or goes straight where the person fixed it
 * ([PhotoSavePlace]). Files remains the normal Android action.
 */
@Composable
internal fun rememberPhotoSaveDestination(
    httpClient: FutachaHttp?, fileSystem: FileSystem?,
    /** The settings as they are now; a change counts from the next press on. */
    preferences: Map<String, String>,
    /** Where 「次からも同じ所に保存する」 is kept; null (no shared settings) leaves the check out of the dialog. */
    store: com.valoser.futacha.shared.classic.ClassicStore?,
    /** Where the save runs; a longer-lived scope keeps it (and its result) when the screen closes. */
    saveScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    onMessage: (String) -> Unit
): (String, () -> Unit) -> Unit {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val lastingWork = saveScope ?: compositionLastingWork
    val scope = lastingWork.asScope
    val message by rememberUpdatedState(onMessage)
    val choice = remember { PhotoSaveChoice() }
    val saving = choice.saving != null
    fun saveToPhotos(target: PhotoSaveRequest, client: FutachaHttp, files: FileSystem, ended: () -> Unit) {
        scope.launchAlwaysCleaning(cleanUp = { ended() }) {
            choice.saveInTurn { saveMediaToPhotos(target.url, client, files) }
                .onSuccess { message("写真に保存しました") }
                .onFailure { message(it.message ?: "写真に保存できませんでした") }
        }
    }
    /** Kept apart from the save: a setting that could not be written stops no picture, and is told. */
    fun keepPlace(place: PhotoSavePlace) {
        if (store == null || !choice.keepsPlace) return
        val _ = lastingWork.launch {
            runSuspendCatchingPreservingCancellation { store.savePreference(PHOTO_SAVE_PLACE_STORAGE_KEY, place.stored) }
                .onFailure { message(PHOTO_SAVE_PLACE_NOT_KEPT) }
        }
    }
    choice.shown?.let { target ->
        PhotoSavePlaceDialog(
            fileOn = choice.saving !== target,
            photosOn = !saving && httpClient != null && fileSystem != null,
            saving = saving,
            keeps = choice.keepsPlace,
            onKeeps = if (store == null) null else { on -> choice.keepsPlace = on },
            onFile = { if (choice.takeForFile(target)) { keepPlace(PhotoSavePlace.FILE); target.saveAsFile() } },
            onPhotos = {
                if (choice.startPhoto(target)) {
                    keepPlace(PhotoSavePlace.PHOTOS)
                    saveToPhotos(target, checkNotNull(httpClient), checkNotNull(fileSystem)) { choice.ended(target) }
                }
            },
            onClose = { choice.close(target) },
        )
    }
    return rememberNewestCall { url, files ->
        val request = PhotoSaveRequest(url, files)
        when (photoSavePlaceNow(preferences, photoLibrarySaveAvailable(), canFetch = httpClient != null && fileSystem != null)) {
            PhotoSavePlace.FILE -> files()
            PhotoSavePlace.ASK -> choice.ask(request)
            PhotoSavePlace.PHOTOS -> if (!choice.startStraight(request)) message("写真に保存中です") else {
                message(choice.straightNotice())
                saveToPhotos(request, checkNotNull(httpClient), checkNotNull(fileSystem)) { choice.straightEnded(request) }
            }
        }
    }
}

internal const val PHOTO_SAVE_FILE_PLACE = "設定の保存先のフォルダ"
internal const val PHOTO_SAVE_KEEP_LABEL = "次からも同じ所に保存する"
internal const val PHOTO_SAVE_KEEP_NOTE = "設定の「画像・動画の保存先」で、いつでも変えられます"
internal const val PHOTO_SAVE_PLACE_NOT_KEPT = "保存先を記録できませんでした。次の保存でも、保存先を選んでください"

/** Which way a picture is saved, where each way puts it, and whether the next ones go there without asking. */
@Composable
internal fun PhotoSavePlaceDialog(
    fileOn: Boolean, photosOn: Boolean, saving: Boolean, keeps: Boolean,
    /** Null: the check is not offered. */
    onKeeps: ((Boolean) -> Unit)?,
    onFile: () -> Unit, onPhotos: () -> Unit, onClose: () -> Unit,
) {
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onClose,
        title = { Text("保存先") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            PlaceButton("ファイルに保存", PHOTO_SAVE_FILE_PLACE, fileOn, onFile)
            PlaceButton(
                if (saving) "保存中…" else "写真に保存",
                "端末の ${AndroidPhotoLibrary.IMAGE_DIRECTORY}（動画は ${AndroidPhotoLibrary.VIDEO_DIRECTORY}）", photosOn, onPhotos
            )
            if (onKeeps != null) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(keeps, role = Role.Checkbox, onValueChange = onKeeps),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = keeps, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
                    Text(PHOTO_SAVE_KEEP_LABEL)
                }
                if (keeps) Text(PHOTO_SAVE_KEEP_NOTE, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
            }
        } },
        confirmButton = { TextButton(onClick = onClose) { Text("閉じる") } }
    ) }
}

@Composable
private fun PlaceButton(label: String, place: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(enabled = enabled, onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Text(label)
            Text(place, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
            outputFileNameOverride = if (com.valoser.futacha.shared.util.isTutorialImageUrl(url)) "tutorial.png" else null, whenWritten = {}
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
