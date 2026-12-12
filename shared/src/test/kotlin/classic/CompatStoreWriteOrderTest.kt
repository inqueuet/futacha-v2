package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Two writes asked for one after the other from one thread (two quick taps of a setting) are stored in that order: the
 * value asked for last is the one kept. They used to start on any IO thread and could reach the store's lock in either
 * order, so an older setting could come back.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatStoreWriteOrderTest {
    @Test
    fun theSettingAskedForLastIsTheOneKept() = runBlocking {
        val root = Files.createTempDirectory("futacha-write-order").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            repeat(300) { round ->
                // Both are started on this one thread, the first before the second.
                val first = launch { store.savePreference("compat.order", "older $round") }
                val second = launch { store.savePreference("compat.order", "newer $round") }
                first.join()
                second.join()
                assertEquals("newer $round", store.loadPreference("compat.order"), "round $round")
            }
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }
}
