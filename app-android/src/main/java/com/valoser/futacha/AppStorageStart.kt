package com.valoser.futacha

import android.content.Context
import com.valoser.futacha.shared.state.AppStateStore

/**
 * The storage steps a process start takes, in order. FutachaApplication runs them at its two points; a device test
 * on HiltTestApplication (which has no FutachaApplication) runs [all]. Twice a step added to the app only was missing
 * in that test's own copy of the list, and the test stopped with the app's error; now there is one list, and
 * StartStepsArchitectureTest refuses these steps called anywhere else.
 */
internal object AppStorageStart {
    /**
     * attachBaseContext: before the content providers and onCreate, so nothing that starts earlier can make an
     * auto-save repository without its index chooser (it would fail, not use index.json).
     */
    fun beforeAnyRepository() {
        com.valoser.futacha.shared.state.room.compat.installSavedThreadIndexChoice()
    }

    /** onCreate, before the stores: the user's database starts opening in the background. */
    fun openDatabase(context: Context) {
        com.valoser.futacha.shared.state.room.compat.CompatDatabases.start(context)
    }

    /** onCreate, once the app's store is made: where the board list is kept is chosen after the database opened. */
    fun chooseBoardStore(store: AppStateStore) {
        store.startBoardStoreChoice()
    }

    /** Device tests on HiltTestApplication: every step, in the app's order. */
    fun all(context: Context, store: AppStateStore) {
        beforeAnyRepository()
        openDatabase(context)
        chooseBoardStore(store)
    }
}
