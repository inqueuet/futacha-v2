package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.state.room.savedthread.RoomSavedThreadIndex
import com.valoser.futacha.shared.util.AndroidFileSystem
import com.valoser.futacha.shared.util.FileSystem

/**
 * 12-S2 (design part 2, 4-1): where a repository's index is kept, decided on its first use - after the user's database
 * opened, not when the repository is made (some are made before that: HistoryImagePainter's `remember`, the auto-save
 * maintenance's lazy one). Null: `index.json`, as before.
 */
internal fun interface SavedThreadIndexChooser {
    /**
     * The tables [repository]'s index is kept in, or null for its index.json. Throws when it cannot be decided now (the
     * database stopped or failed to open this time): the operation fails and the next one asks again.
     */
    suspend fun choose(repository: SavedThreadRepository): RoomSavedThreadIndex?
}

/**
 * 12-S2 (design part 2, 0-2 4 and 4-1): only the app's own auto-save root (`filesDir/futacha/autosaved_threads`) moves
 * to the tables. imported_threads, futacha's save folders (Path, SAF, Bookmark) and としあき(仮) / ふたばー風's save
 * folders keep their index.json: the person can change those folders with file tools, and nothing reconciles rows
 * with folders yet (Phase 13).
 */
internal object SavedThreadIndexRouting {
    /**
     * Tests: replaces the decision for every repository made while it is set - (file system, base directory, whether
     * the base is a SaveLocation other than a path) to a chooser, or null for index.json.
     */
    @Volatile internal var overrideForTest: ((FileSystem, String, Boolean) -> SavedThreadIndexChooser?)? = null

    fun chooserFor(
        fileSystem: FileSystem,
        baseDirectory: String,
        useSaveLocationApi: Boolean,
        isAutoSaveRepository: Boolean,
    ): SavedThreadIndexChooser? {
        overrideForTest?.let { return it(fileSystem, baseDirectory, useSaveLocationApi) }
        if (!isAutoSaveRepository || fileSystem !is AndroidFileSystem) return null
        return com.valoser.futacha.shared.state.room.compat.SavedThreadIndexChoice.chooser(fileSystem.appContext)
    }
}

/** Thrown inside the add's transaction when the thread was deleted after its save started (design 4-3). */
internal class SavedThreadPurgedBeforeSaveException : IllegalStateException("the thread was deleted after this save started")
