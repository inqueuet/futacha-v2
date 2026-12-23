package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.cleanUpAfter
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
 * be slow in a chosen folder). Runs on [lastingWork]: it ends even when the post screen, or the mode, goes; [onFailure] is called when the
 * copy could not be written. The attachment stays either way.
 */
internal fun launchCompatDrawingCopy(
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    fileSystem: FileSystem,
    location: SaveLocation?,
    drawing: ImageData,
    now: Long,
    onFailure: () -> Unit
): Job? {
    if (location == null) return null
    return lastingWork.launch {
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
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun saveCompatDrawingToDraft(
    store: ClassicStore,
    fileSystem: FileSystem,
    origin: ClassicHost,
    drawing: ImageData,
    now: Long
) {
    val owner = when (origin) {
        is ClassicHost.Post -> origin.tabKey
        is ClassicHost.PostBuild -> "build:${origin.boardKey}"
        else -> error("手書き画像の添付先を開けません")
    }
    val locator = persistCompatPostAttachment(fileSystem, owner, drawing).getOrThrow()
    // The draft is changed from what is stored, in one change with the read: the rest of what the form wrote meanwhile
    // stays (a draft read before put back its older text), and the picture replaced is the one that change replaced.
    var previous: String? = null
    try {
        when (origin) {
            is ClassicHost.Post -> { val _ = store.editDraft(origin.tabKey) { reply ->
                previous = reply?.attachmentUri
                reply?.copy(attachmentUri = locator, attachmentIsHandwriting = true, updatedAtEpochMillis = now)
                    ?: ClassicReplyDraft(origin.tabKey, attachmentUri = locator, attachmentIsHandwriting = true, updatedAtEpochMillis = now)
            } }
            is ClassicHost.PostBuild -> { val _ = store.editBuildDraft(origin.boardKey) { build ->
                previous = build?.attachmentUri
                build?.copy(attachmentUri = locator, attachmentIsHandwriting = true, updatedAtEpochMillis = now)
                    ?: ClassicBuildDraft(origin.boardKey, attachmentUri = locator, attachmentIsHandwriting = true, updatedAtEpochMillis = now)
            } }
        }
    } catch (failure: Throwable) {
        // A store can fail/cancel after committing. Delete only when a successful read confirms
        // this payload is unreferenced; an unreadable draft must never lose a possibly saved PNG.
        cleanUpAfter(failure) {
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
