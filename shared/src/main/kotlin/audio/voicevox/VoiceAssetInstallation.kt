package com.valoser.futacha.shared.audio.voicevox

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path

/** Recover moves left between publication steps by process death, before the caller cleans staging. */
internal fun recoverInterruptedVoicePack(fileSystem: FileSystem, model: Path, staging: Path, current: Path) {
    val stagedModel = staging.resolve("0.vvm")
    val previous = requireNotNull(current.parent).resolve("${current.name}.previous")
    if (fileSystem.exists(stagedModel) && !fileSystem.exists(model)) fileSystem.atomicMove(stagedModel, model)
    if (!fileSystem.exists(current) && fileSystem.exists(previous)) fileSystem.atomicMove(previous, current)
    // The new pack was published but the former one was not removed (audit 35): only the leftover goes.
    if (fileSystem.exists(current) && fileSystem.exists(previous)) {
        val _ = runCatching { fileSystem.deleteRecursively(previous, mustExist = false) }
    }
}

/**
 * Publication boundary for an already verified model and extracted dictionary.
 * The caller owns exclusive VoiceAssetAccess mutation and cleans staging on failure.
 *
 * The former installation is set aside rather than deleted first. If the final move fails or is cancelled,
 * the verified model returns to its download path (outside the disposable staging) and the former pack is
 * restored, so a retry needs no new transfer and reading keeps the old data meanwhile (L6).
 */
internal suspend fun promoteVerifiedVoicePack(fileSystem: FileSystem, model: Path, staging: Path, current: Path) {
    currentCoroutineContext().ensureActive()
    val stagedModel = staging.resolve("0.vvm")
    val previous = requireNotNull(current.parent).resolve("${current.name}.previous")
    fileSystem.deleteRecursively(previous, mustExist = false)
    fileSystem.atomicMove(model, stagedModel)
    var setAside = false
    try {
        if (fileSystem.metadataOrNull(current) != null) {
            fileSystem.atomicMove(current, previous)
            setAside = true
        }
        fileSystem.atomicMove(staging, current)
    } catch (failure: Throwable) {
        withContext(NonCancellable) {
            val _ = runCatching { if (fileSystem.metadataOrNull(stagedModel) != null) fileSystem.atomicMove(stagedModel, model) }
            if (setAside && fileSystem.metadataOrNull(current) == null) { val _ = runCatching { fileSystem.atomicMove(previous, current) } }
        }
        throw failure
    }
    // Published: a failure to remove the former pack must not fail the install (audit 35); the next recovery
    // removes the leftover.
    val _ = runCatching { fileSystem.deleteRecursively(previous, mustExist = false) }
}
