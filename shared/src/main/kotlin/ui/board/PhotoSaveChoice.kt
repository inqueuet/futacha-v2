@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.WorkQueueFull

/** Where a single picture or video goes when it is saved: the setting 「画像・動画の保存先」, shared by the four modes. */
internal enum class PhotoSavePlace(val label: String, val stored: String) {
    ASK("毎回選ぶ", "ask"), FILE("ファイル", "file"), PHOTOS("写真", "photos");

    companion object {
        /** An unset or unknown value asks, as before the setting. */
        fun of(value: String?): PhotoSavePlace =
            value?.trim().let { text -> entries.firstOrNull { it.stored == text || it.label == text } } ?: ASK

        fun chosen(preferences: Map<String, String>): PhotoSavePlace =
            of(preferences.classicPreferenceValue("storage", PHOTO_SAVE_PLACE_PREFERENCE_KEY))
    }
}

internal const val PHOTO_SAVE_PLACE_PREFERENCE_KEY = "commonPhotoSavePlace"

/** The setting's own key in the shared store: what the settings page writes, and the dialog's check. */
internal val PHOTO_SAVE_PLACE_STORAGE_KEY = classicPreferenceStorageKey("storage", PHOTO_SAVE_PLACE_PREFERENCE_KEY)

/** Pictures on their way into the gallery from one screen, waiting and running together; one more is refused, and told. */
internal const val PHOTO_SAVES_MAX = 32
internal const val PHOTO_SAVES_FULL = "写真への保存がたくさん待っています。少し待ってから、もう一度保存してください"

/**
 * What a press of 「保存」 does now. A phone with no gallery save only has files; a fixed 「写真」 that cannot be carried out
 * ([canFetch]: nothing to fetch the picture with) asks, so that the person sees which way is left.
 */
internal fun photoSavePlaceNow(preferences: Map<String, String>, galleryAvailable: Boolean, canFetch: Boolean): PhotoSavePlace {
    if (!galleryAvailable) return PhotoSavePlace.FILE
    val chosen = PhotoSavePlace.chosen(preferences)
    return if (chosen == PhotoSavePlace.PHOTOS && !canFetch) PhotoSavePlace.ASK else chosen
}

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

    /** 「次からも同じ所に保存する」 of the dialog that is open: off again for every picture asked about. */
    var keepsPlace by mutableStateOf(false)

    /** The picture on its way into the gallery; one at a time. */
    var saving by mutableStateOf<PhotoSaveRequest?>(null)
        private set

    private val galleryQueue = WorkQueue("photo-library-saves", maxRequests = PHOTO_SAVES_MAX)

    /**
     * Runs [save] once every picture before it is in the gallery, whether the dialog or the setting sent them there. A
     * caller that is cancelled goes on only after [save] ended, its clean-up included, so its picture is not taken as
     * free to save again while the copy still runs. A failure comes back with the words to show.
     */
    suspend fun saveInTurn(save: suspend () -> Unit): Result<Unit> =
        galleryQueue.run(WorkQueue.CallerCancel.WaitsForItsWork) { save() }.recoverCatching { failure ->
            throw if (failure is WorkQueueFull) IllegalStateException(PHOTO_SAVES_FULL, failure) else failure
        }

    private val straight = mutableListOf<PhotoSaveRequest>()

    /** Whether [request], sent by the setting without a dialog, now starts; not while the same picture is on its way. */
    fun startStraight(request: PhotoSaveRequest): Boolean {
        if (saving?.url == request.url || straight.any { it.url == request.url }) return false
        straight += request
        return true
    }

    /** Said once [startStraight] took a save sent by the setting: one that waits for the picture before it says so. */
    fun straightNotice(): String =
        if (saving != null || straight.size > 1) "前の画像を保存しています。終わり次第、写真に保存します" else "写真に保存しています…"

    fun straightEnded(request: PhotoSaveRequest) {
        straight.removeAll { it === request }
    }

    fun ask(request: PhotoSaveRequest) {
        if (shown != null) return
        keepsPlace = false
        shown = request
    }

    /** Whether [request] now goes to a file; true once, and not for a picture already on its way into the gallery. */
    fun takeForFile(request: PhotoSaveRequest): Boolean {
        if (shown !== request || saving === request) return false
        shown = null
        return true
    }

    /** Whether the gallery save of [request] now starts; true once. */
    fun startPhoto(request: PhotoSaveRequest): Boolean {
        if (shown !== request || saving != null || straight.any { it.url == request.url }) return false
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
