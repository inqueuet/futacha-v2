package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One picture asked to be saved: its address, and what saves it as a file. */
internal class PhotoSaveRequest(val url: String, val saveAsFile: () -> Unit)

/**
 * What the "ファイルに保存／写真に保存" dialog shows and what runs. Each press is decided here, on the state as it is at the
 * press: a button is drawn disabled only at the next frame, so two presses before it both came through, and each put a
 * picture of its own into the gallery. The dialog and the save are kept apart: the dialog closes while the save runs (a
 * gallery that never answers held the screen), and a save that ends closes only its own dialog.
 */
@Stable
internal class PhotoSaveChoice {
    /** The picture the dialog is open for. */
    var shown by mutableStateOf<PhotoSaveRequest?>(null)
        private set

    /** The picture on its way into the gallery; one at a time. */
    var saving by mutableStateOf<PhotoSaveRequest?>(null)
        private set

    fun ask(request: PhotoSaveRequest) {
        if (shown == null) shown = request
    }

    /** Whether [request] now goes to a file; true once, and not for a picture already on its way into the gallery. */
    fun takeForFile(request: PhotoSaveRequest): Boolean {
        if (shown !== request || saving === request) return false
        shown = null
        return true
    }

    /** Whether the gallery save of [request] now starts; true once. */
    fun startPhoto(request: PhotoSaveRequest): Boolean {
        if (shown !== request || saving != null) return false
        saving = request
        return true
    }

    /** The dialog goes; a save that runs goes on and tells its end. */
    fun close(request: PhotoSaveRequest) {
        if (shown === request) shown = null
    }

    fun ended(request: PhotoSaveRequest) {
        if (saving === request) saving = null
        close(request)
    }
}
