@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.material.icons.filled.Share
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.Job
import androidx.compose.foundation.pager.PagerState
import com.valoser.futacha.shared.util.StateRef
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
internal fun saveToshiakiViewerMediaNow(
    mediaUrl: String, shareAfterSave: Boolean, selectedLocation: SaveLocation?,
    fileSystem: FileSystem?,
    mediaSaver: SingleMediaSaveService?,
    messageRef: StateRef<String?>,
    messageState: ToshiakiResultMessageState,
    onSaveNotice: (String) -> Unit,
    saveCoroutineScope: com.valoser.futacha.shared.ui.LastingWork,
    savingUrls: SnapshotStateList<String>,
    scope: CoroutineScope,
    screenPresent: BooleanArray,
    share: (String, String, String?) -> Unit,
    tab: ClassicTab,
) {
    var message by messageRef

    if (mediaUrl in savingUrls) return
    // Claim the guard before the coroutine is dispatched (E-13).
    savingUrls += mediaUrl
    (if (shareAfterSave) scope else saveCoroutineScope.asScope).launchCompatScreenAction("CompatViewerSave", { failure ->
        val text = failure.toCompatUserMessage("画像を保存できませんでした")
        if (screenPresent[0]) message = text else onSaveNotice(text)
    }) {
        try {
            val saver = mediaSaver
            val fs = fileSystem
            if (saver == null || fs == null) {
                message = if (shareAfterSave) "画像共有を初期化できませんでした" else "保存機能を初期化できませんでした"
            } else {
                saver.saveMedia(
                    mediaUrl,
                    tab.boardKey,
                    tab.threadNo,
                    baseSaveLocation = selectedLocation,
                    storageDirectoryOverride = if (shareAfterSave) null else "",
                    useTypeSubdirectory = shareAfterSave,
                    whenWritten = {}
                )
                    .onSuccess { saved ->
                        if (shareAfterSave) {
                            val mime = if (saved.mediaType.name == "VIDEO") "video/*" else "image/*"
                            share(
                                mediaUrl,
                                mime,
                                fs.resolveSavedFile(selectedLocation ?: SaveLocation.Path(MANUAL_SAVE_DIRECTORY), saved.relativePath).getOrThrow()
                            )
                        } else {
                            val text = toshiakiMediaSaveCompletionMessage(saved, fs, selectedLocation)
                            if (screenPresent[0]) {
                                message = text
                                messageState.attach(ToshiakiSaveResultAction.Share(saved, selectedLocation))
                            } else onSaveNotice(text)
                        }
                    }
                    .onFailure {
                        val text = it.toCompatUserMessage(
                            if (shareAfterSave) "画像を共有できませんでした" else "画像を保存できませんでした"
                        )
                        if (screenPresent[0]) message = text else onSaveNotice(text)
                    }
            }
        } finally { savingUrls.remove(mediaUrl) }
    }

}
