package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey

internal fun Map<String, String>.toshiakiManualSaveLocation(): SaveLocation? =
    parseCompatSaveLocation(classicPreferenceValue("storage", "dummyDownloadDir", "保存ファイルの保存先"))

internal fun createCompatSavedThreadRepository(fileSystem: FileSystem, location: SaveLocation?): SavedThreadRepository =
    StoreFactory.savedThreadRepository(
        fileSystem,
        baseDirectory = (location as? SaveLocation.Path)?.path ?: MANUAL_SAVE_DIRECTORY,
        baseSaveLocation = location
    )

internal suspend fun completeCompatThreadSave(
    saved: SavedThread,
    fileSystem: FileSystem,
    location: SaveLocation?
): String {
    val indexed = createCompatSavedThreadRepository(fileSystem, location).addThreadToIndex(saved, startedAtMillis = saved.savedAt) // begun when pressed
    return buildString {
        append(toshiakiThreadSaveCompletionMessage(saved))
        append("\n保存先: ").append(manualSaveDestinationLabel(fileSystem, location))
        if (indexed.isFailure) append("\n保存一覧に反映できませんでした。保存先を確認してください。")
    }
}

internal fun manualSaveDestinationLabel(fileSystem: FileSystem, location: SaveLocation?): String = when (location) {
    is SaveLocation.TreeUri -> "選択したフォルダ（${location.uri.substringAfterLast('/').replace("%3A", ":").replace("%2F", "/")}）"
    is SaveLocation.Bookmark -> "「ファイル」で選択したフォルダ"
    is SaveLocation.Path -> fileSystem.resolveAbsolutePath(location.path)
    null -> fileSystem.resolveAbsolutePath(MANUAL_SAVE_DIRECTORY)
}

@androidx.compose.runtime.Composable
internal fun rememberCompatManualSaveDestinationLauncher(
    store: com.valoser.futacha.shared.classic.ClassicStore,
    preferences: Map<String, String>,
    onFailure: (Throwable) -> Unit
): ((SaveLocation?) -> Unit) -> Unit {
    return com.valoser.futacha.shared.ui.board.rememberManualSaveDestinationLauncher(
        location = preferences.toshiakiManualSaveLocation(),
        onSelected = { location ->
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                store.savePreference(classicPreferenceStorageKey("storage", "dummyDownloadDir"),
                    with(SaveLocation.Companion) { location.toRawString() })
            }.fold(
                onSuccess = { com.valoser.futacha.shared.ui.board.SaveFolderRecord.RECORDED },
                onFailure = { onFailure(it); com.valoser.futacha.shared.ui.board.SaveFolderRecord.NOT_RECORDED }
            )
        }
    )
}

internal fun toshiakiMediaSaveCompletionMessage(
    saved: com.valoser.futacha.shared.service.SavedMediaFile,
    fileSystem: FileSystem,
    location: SaveLocation?
): String = "${saved.fileName}を保存しました\n保存先: ${manualSaveDestinationLabel(fileSystem, location)}/${saved.relativePath}\nファイルとして保存しました。写真アプリへ追加する場合は「共有」を使ってください。"
