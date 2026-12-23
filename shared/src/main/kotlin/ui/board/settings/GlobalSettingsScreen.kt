package com.valoser.futacha.shared.ui.board.settings

import androidx.compose.runtime.Composable
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.SavedThreadRepository
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.ui.board.ProvideThreadTextSizeTypography
import com.valoser.futacha.shared.ui.board.ScreenPreferencesCallbacks
import com.valoser.futacha.shared.ui.board.ScreenPreferencesState
import com.valoser.futacha.shared.ui.board.autoSavedThreadRepository
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.preferencesCallbacks
import com.valoser.futacha.shared.ui.board.preferencesState

internal enum class GlobalSettingsAction {
    Cookies,
    Email,
    X,
    Developer,
    PrivacyPolicy
}

@Composable
internal fun GlobalSettingsScreen(
    onBack: () -> Unit,
    preferencesState: ScreenPreferencesState,
    preferencesCallbacks: ScreenPreferencesCallbacks = ScreenPreferencesCallbacks(),
    onOpenCookieManager: (() -> Unit)? = null,
    historyEntries: List<ThreadHistoryEntry>,
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = null,
    autoSavedThreadRepository: SavedThreadRepository? = null,
    openFileManagerPickerRequest: Int = 0,
    onFileManagerPickerRequestTaken: () -> Unit = {}
) {
    val runtime = rememberGlobalSettingsScreenRuntime(
        onBack = onBack,
        preferencesState = preferencesState,
        preferencesCallbacks = preferencesCallbacks,
        onOpenCookieManager = onOpenCookieManager,
        historyEntries = historyEntries,
        fileSystem = fileSystem,
        autoSavedThreadRepository = autoSavedThreadRepository,
        openFileManagerPickerRequest = openFileManagerPickerRequest,
        onFileManagerPickerRequestTaken = onFileManagerPickerRequestTaken
    )

    BackHandler(onBack = onBack)
    ProvideThreadTextSizeTypography(preferencesState.threadBodyTextSize) {
        GlobalSettingsScaffold(bindings = runtime.scaffoldBindings)
        GlobalSettingsFileManagerPickerHost(
            isVisible = runtime.isFileManagerPickerVisible,
            onDismiss = runtime.onDismissFileManagerPicker,
            onFileManagerSelected = runtime.onFileManagerSelected
        )
    }
}

