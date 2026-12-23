package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.DEFAULT_MANUAL_SAVE_ROOT
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation

internal data class FutachaSavedThreadsRepositories(
    val currentRepository: SavedThreadRepository?,
    val legacyRepository: SavedThreadRepository?
)

internal data class FutachaSavedThreadsRepositoryInputs(
    val fileSystem: FileSystem?,
    val manualSaveDirectory: String,
    val manualSaveLocation: SaveLocation
)

internal data class FutachaActiveSavedThreadsRepositoryInputs(
    val currentRepository: SavedThreadRepository?,
    val legacyRepository: SavedThreadRepository?
)

internal fun buildFutachaSavedThreadsRepositories(
    inputs: FutachaSavedThreadsRepositoryInputs
): FutachaSavedThreadsRepositories {
    val currentRepository = inputs.fileSystem?.let { fs ->
        StoreFactory.savedThreadRepository(
            fs,
            baseDirectory = inputs.manualSaveDirectory,
            baseSaveLocation = inputs.manualSaveLocation
        )
    }
    val shouldUseLegacyFallback = inputs.fileSystem != null &&
        !(inputs.manualSaveLocation is SaveLocation.Path &&
            isDefaultManualSaveRoot(inputs.manualSaveDirectory))
    val legacyRepository = if (!shouldUseLegacyFallback) {
        null
    } else {
        StoreFactory.savedThreadRepository(
            inputs.fileSystem,
            baseDirectory = DEFAULT_MANUAL_SAVE_ROOT,
            baseSaveLocation = SaveLocation.Path(DEFAULT_MANUAL_SAVE_ROOT)
        )
    }
    return FutachaSavedThreadsRepositories(
        currentRepository = currentRepository,
        legacyRepository = legacyRepository
    )
}

internal suspend fun shouldResetInaccessibleManualSaveBookmark(
    fileSystem: FileSystem?,
    manualSaveLocation: SaveLocation
): Boolean {
    if (manualSaveLocation !is SaveLocation.Bookmark || fileSystem == null) {
        return false
    }
    // Shown as missing only when known to be gone (a failed lookup used to show it missing too).
    return fileSystem.presence(manualSaveLocation, "") == FilePresence.Missing
}

internal fun resolveFutachaManualSaveDirectoryDisplay(
    fileSystem: FileSystem?,
    manualSaveDirectory: String,
    manualSaveLocation: SaveLocation
): String? {
    return when (manualSaveLocation) {
        is SaveLocation.TreeUri -> "SAF: ${manualSaveLocation.uri}"
        is SaveLocation.Bookmark -> "Bookmark: 保存先が選択済みです"
        is SaveLocation.Path -> {
            runCatching { fileSystem?.resolveAbsolutePath(manualSaveDirectory) }.getOrNull()
        }
    }
}

internal fun selectPreferredSavedThreadsRepository(
    currentRepository: SavedThreadRepository?,
    legacyRepository: SavedThreadRepository?,
    currentCount: Int,
    legacyCount: Int
): SavedThreadRepository? {
    return when {
        currentRepository == null -> legacyRepository
        legacyRepository == null -> currentRepository
        currentCount > 0 -> currentRepository
        legacyCount > 0 -> legacyRepository
        else -> currentRepository
    }
}

internal suspend fun resolveActiveSavedThreadsRepository(
    inputs: FutachaActiveSavedThreadsRepositoryInputs
): SavedThreadRepository? {
    if (inputs.currentRepository == null) {
        return inputs.legacyRepository
    }
    // Not counted is not "none": the folder in use is shown, which tells that it cannot be read.
    val currentCount = runSuspendCatchingPreservingCancellation {
        inputs.currentRepository.getThreadCount()
    }.getOrElse { return inputs.currentRepository }
    val legacyCount = inputs.legacyRepository?.let {
        runSuspendCatchingPreservingCancellation { it.getThreadCount() }.getOrDefault(0)
    } ?: 0
    return selectPreferredSavedThreadsRepository(
        currentRepository = inputs.currentRepository,
        legacyRepository = inputs.legacyRepository,
        currentCount = currentCount,
        legacyCount = legacyCount
    )
}

internal fun isDefaultManualSaveRoot(directory: String): Boolean {
    val normalized = directory.trim().removePrefix("./").trimEnd('/')
    return normalized.equals(DEFAULT_MANUAL_SAVE_ROOT, ignoreCase = true)
}
