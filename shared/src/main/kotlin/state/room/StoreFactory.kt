package com.valoser.futacha.shared.state.room

import android.content.Context
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.createAppStateStore
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.model.SaveLocation

/**
 * 12-S0 (design 8-4): the one place the three stores may be constructed. StoreConstructionSourceTest fails when a
 * product source constructs one anywhere else, except the sites listed there as not yet moved (part 2 moves them,
 * so that the migration gate in each store's first open cannot be bypassed by a store made on the side).
 *
 * 12-S2 (design part 2, 4-1): every SavedThreadRepository is made here. The app's own auto-save root decides on its
 * first use - after waiting for the user's database - whether its index is the auto-save index tables or index.json
 * (SavedThreadIndexRouting), so a repository made before the database opened still uses the right one.
 */
object StoreFactory {
    fun savedThreadRepository(
        fileSystem: FileSystem,
        baseDirectory: String = MANUAL_SAVE_DIRECTORY,
        baseSaveLocation: SaveLocation? = null,
    ): SavedThreadRepository = SavedThreadRepository(fileSystem, baseDirectory, baseSaveLocation)

    /** [databaseName]: the user's database; 12-S6's BoardImportRehearsal (the kill tests) gives a throwaway one. */
    fun compatibilityStore(
        context: Context,
        fileSystem: FileSystem?,
        databaseName: String = com.valoser.futacha.shared.state.room.compat.CompatDatabases.DEFAULT_NAME,
    ): AndroidCompatibilityStore = AndroidCompatibilityStore(context, fileSystem, databaseName)

    /** 12-S6: [compatibilityStore] is the app's one store (design §4), handed over lazily. */
    fun appStateStore(
        context: Context?,
        fileSystem: FileSystem?,
        compatibilityStore: (() -> AndroidCompatibilityStore)? = null,
    ): AppStateStore = createAppStateStore(context, fileSystem, compatibilityStore)
}
