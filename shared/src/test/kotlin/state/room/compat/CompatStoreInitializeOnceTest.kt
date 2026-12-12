package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** Audit 2026-12-08 S04-01: the board import and the history import ran the store's whole start-up again each time. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatStoreInitializeOnceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun theImportsDoNotRunTheStoresStartUpAgain() = runBlocking {
        val root = Files.createTempDirectory("futacha-init-once").toFile()
        val name = "init-once-${System.nanoTime()}.db"
        context.deleteDatabase(name)
        val store = AndroidCompatibilityStore(context, JvmFileSystem(root), name)
        try {
            var raw: String? = "[]"
            val source = AppBoardsSource({ raw }, { raw = it }, { raw = null }, File(root, "data").apply { mkdirs() },
                File(root, "pre-room"), File(root, "nobackup/room-sources/app_boards.moved"))
            store.ensureInitialized()
            val runs = store.initializeRunsForTest
            AppBoardsImporter(store, source).run()
            AppBoardsImporter(store, source).run()
            store.importCompatHistory()
            assertEquals(runs, store.initializeRunsForTest)
        } finally { store.closeForTest(); root.deleteRecursively() }
    }
}
