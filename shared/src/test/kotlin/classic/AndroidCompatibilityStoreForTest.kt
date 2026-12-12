package com.valoser.futacha.shared.classic

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.flow.first

/**
 * The real Android store, as the tests' replacement for the removed desktop store.
 * One database per file-system root, so a second store on the same root reopens
 * the same data (the tests' "restart"). Robolectric gives every test a fresh app.
 */
fun androidCompatibilityStore(
    fileSystem: FileSystem,
    nowMillis: () -> Long = System::currentTimeMillis
): AndroidCompatibilityStore {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val root = fileSystem.resolveAbsolutePath("")
    val name = "compat-" + root.hashCode().toUInt().toString(16) + ".db"
    return AndroidCompatibilityStore(context, fileSystem, name, nowMillis)
        // 12-S6 §8-1: the table route is on Room only, and the log compares the helper's statements (a) with Room's (b):
        // the tests on the table are pinned by their expectations and BoardPassOnTableEquivalenceTest, not by a log.
        // 12-S7 §8-1: likewise for としあき(仮)'s history on history_entry's rows (taken as imported before the first read).
        .also { store -> if (com.valoser.futacha.shared.classic.shared.HistoryRouteForTest.onTable) store.takeHistoryAsOnTableForTest() }
        .also { store ->
            if (!com.valoser.futacha.shared.classic.shared.BoardRouteForTest.onTable && !com.valoser.futacha.shared.classic.shared.HistoryRouteForTest.onTable) {
                CompatSqlLogForTest.attach(store, context, name)
            }
        }
}

/** The desktop store's synchronous close(), for the tests that reopen a store. */
fun AndroidCompatibilityStore.close() = kotlinx.coroutines.runBlocking { closeForTest() }

/**
 * Registers a board for a test that writes tabs or history directly. The Android
 * store enforces the board foreign key; the app always imports the board first
 * (FutachaThreadFeatures / ToshiakiApp), the desktop store did not check.
 */
suspend fun ClassicStore.registerTestBoard(key: String, name: String = key) {
    if (boards.first().any { it.key == key }) return
    val url = "https://may.2chan.net/$key/"
    upsertBoard(ClassicBoard(key, name, url, url, boards.first().size))
}
