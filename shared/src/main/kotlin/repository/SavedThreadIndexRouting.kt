package com.valoser.futacha.shared.repository

import android.content.Context
import com.valoser.futacha.shared.util.AndroidFileSystem
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.model.SavedThreadIndex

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
    suspend fun choose(repository: SavedThreadRepository): SavedThreadIndexTable?
}

/**
 * 12-S2: the auto-save index kept in the user database's tables, as the repository uses it. The tables are part of
 * the user database (state.room), which uses repositories, so the repository knows them only through this
 * interface (Phase 14 stage 7: no two-way package dependency); `state.room.savedthread.RoomSavedThreadIndex`
 * implements it.
 */
internal interface SavedThreadIndexTable {
    /** The copy in memory of the index last read or written, if any. */
    val current: SavedThreadIndex?
    suspend fun read(currentRevision: Long, nowMillis: () -> Long): SavedThreadIndex
    suspend fun write(next: SavedThreadIndex, currentRevision: Long, inTransaction: () -> Unit = {})
    /** After a write under [writtenRevision]: the copy in memory stands for that revision. */
    fun markWritten(writtenRevision: Long)
    /** Forgets the copy in memory (a write that failed, whose rows are not known). */
    fun forget()
    /** Design 4-5: the identities of the save folders read by an earlier process, kept beside the index. */
    fun folderIdentities(): SavedThreadFolderIdentityTable
}

/** Design 4-5: a save folder whose metadata.json kept its time is not read again; see [SavedThreadIndexTable]. */
internal interface SavedThreadFolderIdentityTable {
    suspend fun identityIfUnchanged(storageId: String, metadataMtime: Long?): String?
    fun learnt(storageId: String, identity: String, metadataMtime: Long?)
    suspend fun finishScan(children: Set<String>, complete: Boolean)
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
    /**
     * How the auto-save root's tables are chosen, installed by `state.room.compat.SavedThreadIndexChoice.install`
     * when the app starts (FutachaApplication.onCreate, before anything is injected). Not installed is a mistake,
     * not a reason to keep index.json: the auto-save root then fails loudly instead of using the wrong index.
     */
    @Volatile internal var tablesChooser: ((Context) -> SavedThreadIndexChooser)? = null

    @Volatile internal var overrideForTest: ((FileSystem, String, Boolean) -> SavedThreadIndexChooser?)? = null

    fun chooserFor(
        fileSystem: FileSystem,
        baseDirectory: String,
        useSaveLocationApi: Boolean,
        isAutoSaveRepository: Boolean,
    ): SavedThreadIndexChooser? {
        overrideForTest?.let { return it(fileSystem, baseDirectory, useSaveLocationApi) }
        if (!isAutoSaveRepository || fileSystem !is AndroidFileSystem) return null
        val chooser = checkNotNull(tablesChooser) {
            "the auto-save index chooser is not installed (SavedThreadIndexChoice.install at app start)"
        }
        return chooser(fileSystem.appContext)
    }
}

/** Thrown inside the add's transaction when the thread was deleted after its save started (design 4-3). */
internal class SavedThreadPurgedBeforeSaveException : IllegalStateException("the thread was deleted after this save started")
