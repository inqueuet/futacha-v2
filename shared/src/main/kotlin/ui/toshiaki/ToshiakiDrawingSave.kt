package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.state.classicstore.deleteCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.persistCompatDrawingCopy
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment

/**
 * Writes the person's copy of a handwritten picture to "手書きファイルの保存先" (when set) after the picture is attached,
 * without holding the attachment up (L39: every mode kept the drawing screen busy until the copy was written, which can
 * be slow in a chosen folder). Runs on [scope], which should outlive the post screen; [onFailure] is called when the
 * copy could not be written. The attachment stays either way.
 */
internal fun launchCompatDrawingCopy(
    scope: CoroutineScope,
    fileSystem: FileSystem,
    location: SaveLocation?,
    drawing: ImageData,
    now: Long,
    onFailure: () -> Unit
): Job? {
    if (location == null) return null
    return scope.launch {
        val failed = try {
            persistCompatDrawingCopy(fileSystem, location, drawing, now)?.isFailure == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
        if (failed) onFailure()
    }
}

/** Saves the private PNG and its draft reference; the person's copy is written separately ([launchCompatDrawingCopy]). */
internal suspend fun saveCompatDrawingToDraft(
    store: ClassicStore,
    fileSystem: FileSystem,
    origin: ClassicHost,
    drawing: ImageData,
    now: Long
) {
    val reply = (origin as? ClassicHost.Post)?.let { store.loadDraft(it.tabKey) }
    val build = (origin as? ClassicHost.PostBuild)?.let { store.loadBuildDraft(it.boardKey) }
    val owner = when (origin) {
        is ClassicHost.Post -> origin.tabKey
        is ClassicHost.PostBuild -> "build:${origin.boardKey}"
        else -> error("手書き画像の添付先を開けません")
    }
    val previous = reply?.attachmentUri ?: build?.attachmentUri
    val locator = persistCompatPostAttachment(fileSystem, owner, drawing).getOrThrow()
    try {
        when (origin) {
            is ClassicHost.Post -> store.saveDraft(reply?.copy(attachmentUri = locator,
                attachmentIsHandwriting = true, updatedAtEpochMillis = now)
                ?: ClassicReplyDraft(origin.tabKey, attachmentUri = locator,
                    attachmentIsHandwriting = true, updatedAtEpochMillis = now))
            is ClassicHost.PostBuild -> store.saveBuildDraft(build?.copy(attachmentUri = locator,
                attachmentIsHandwriting = true, updatedAtEpochMillis = now)
                ?: ClassicBuildDraft(origin.boardKey, attachmentUri = locator,
                    attachmentIsHandwriting = true, updatedAtEpochMillis = now))
        }
    } catch (failure: Throwable) {
        // A store can fail/cancel after committing. Delete only when a successful read confirms
        // this payload is unreferenced; an unreadable draft must never lose a possibly saved PNG.
        withContext(NonCancellable) {
            val referenced = runSuspendCatchingPreservingCancellation {
                when (origin) {
                    is ClassicHost.Post -> store.loadDraft(origin.tabKey)?.attachmentUri
                    is ClassicHost.PostBuild -> store.loadBuildDraft(origin.boardKey)?.attachmentUri
                }
            }
            if (referenced.isSuccess && referenced.getOrNull() != locator) {
                deleteCompatPostAttachment(fileSystem, locator, deleteContainer = true)
            }
        }
        throw failure
    }
    previous?.takeIf { it != locator }?.let {
        deleteCompatPostAttachment(fileSystem, it, deleteContainer = true)
            .onFailure { Logger.w("CompatibilityDrawing", "Could not remove the previous attachment") }
    }
}
