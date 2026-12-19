package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * What the screens are shown is what the database holds, in the order the writes committed: a write shows its change
 * under the store's lock, right after its commit, so a later write's showing is never hidden by an earlier one shown
 * late.
 *
 * Before 2026-12-15 two writes (a scroll anchor, the tabs read by a shared thread save) showed their change after the
 * write had returned, outside the lock, on the caller's thread: a caller that resumed late put an older list over the
 * newer one, and the screens kept it until the next full read.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatPublishOrderTest {
    @Test fun aWriteShownLateNeverHidesALaterWrite() = runBlocking {
        val root = Files.createTempDirectory("compat-publish-order").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        val callerThread = Executors.newSingleThreadExecutor()
        try {
            store.initialize()
            val url = "https://may.2chan.net/b/res/320.htm"
            val now = System.currentTimeMillis()
            store.registerTestBoard("b", "板")
            val tab = ClassicTab(compatTabKey(url), url, url, "b", "板", "320", "スレ", insertedAtEpochMillis = now,
                contentUpdatedAtEpochMillis = now)
            store.openTab(tab, ClassicHistoryEntry(url, url, "b", "板", "320", "スレ", contentUpdatedAtEpochMillis = now,
                lastVisitedEpochMillis = now))
            val first = ScrollAnchor(postNo = "330", fallbackIndex = 4)
            val second = ScrollAnchor(postNo = "340", fallbackIndex = 9)

            // The first write's caller is held right after its commit: its thread is busy until the second write ended.
            val held = CountDownLatch(1)
            store.beforeCommitForTest = {
                store.beforeCommitForTest = null
                callerThread.execute { held.await(30, TimeUnit.SECONDS) }
            }
            val firstWrite = launch(callerThread.asCoroutineDispatcher()) { store.updateScrollAnchor(tab.key, first) }
            withTimeout(10_000) { while (store.beforeCommitForTest != null) kotlinx.coroutines.delay(5) }
            launch(Dispatchers.Default) { store.updateScrollAnchor(tab.key, second) }.join()
            held.countDown()
            firstWrite.join()

            assertEquals(second, store.tabs.first().single { it.key == tab.key }.scrollAnchor, "the tabs shown")
            assertEquals(second, store.history.first().single { it.canonicalUrl == url }.scrollAnchor, "the history shown")
        } finally {
            callerThread.shutdownNow()
            store.close()
            root.deleteRecursively()
        }
    }
}
