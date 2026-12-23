package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/**
 * A write a store was asked for is stored even when its caller is cancelled meanwhile: a screen left, a dialog closed or
 * a mode changed while the write was under way or waited its turn behind another. Before, the store stopped with its
 * caller, and the change the person made was cut or dropped (`OwnerWritesFinishArchitectureTest` keeps every
 * write on the parts this tests).
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class StoreWritesFinishOnceAskedTest {
    /** A setting whose caller goes while the storage writes it. */
    @Test fun aSettingUnderWayIsStoredWhenItsCallerGoes() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val storage = object : BaseInMemoryPlatformStateStorage() {
            override suspend fun updateBackgroundRefreshEnabled(enabled: Boolean) {
                entered.complete(Unit)
                release.await()
                super.updateBackgroundRefreshEnabled(enabled)
            }
        }
        val store = AppStateStore(storage, null)
        val before = store.isBackgroundRefreshEnabled.first()
        val caller = launch(Dispatchers.Default) { store.setBackgroundRefreshEnabled(!before) }
        withTimeout(10_000) { entered.await() }
        caller.cancel()
        release.complete(Unit)
        caller.join()

        assertEquals(!before, store.isBackgroundRefreshEnabled.first(), "the setting the caller asked for")
    }

    /** An edit of a list waiting behind another edit of it, whose caller goes before its turn came. */
    @Test fun anEditWaitingItsTurnIsStoredWhenItsCallerGoes() = runBlocking {
        val firstEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val storage = object : BaseInMemoryPlatformStateStorage() {
            override suspend fun updateNgWordsJson(value: String) {
                if (!firstEntered.isCompleted) {
                    firstEntered.complete(Unit)
                    release.await()
                }
                super.updateNgWordsJson(value)
            }
        }
        val store = AppStateStore(storage, null)
        val first = launch(Dispatchers.Default) { store.updateNgWords { it + "一つ目" } }
        withTimeout(10_000) { firstEntered.await() }
        val second = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { store.updateNgWords { it + "二つ目" } }
        yield()
        second.cancel() // its caller goes; the write itself waits for the first one
        assertTrue(second.isCancelled)
        release.complete(Unit)
        first.join()
        second.join()

        assertEquals(listOf("一つ目", "二つ目"), store.ngWords.first(), "both edits, in the order asked")
    }

    /** A write of the classic modes' store waiting on the writer behind another, whose caller goes before its turn. */
    @Test fun aClassicWriteWaitingItsTurnIsStoredWhenItsCallerGoes() = runBlocking {
        val root = Files.createTempDirectory("compat-finish-once-asked").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            val held = CountDownLatch(1)
            val inFirst = CountDownLatch(1)
            store.beforeCommitForTest = {
                store.beforeCommitForTest = null
                inFirst.countDown()
                held.await(30, TimeUnit.SECONDS)
            }
            val first = launch(Dispatchers.Default) { store.savePreference("compat.finish.first", "1") }
            assertTrue(inFirst.await(10, TimeUnit.SECONDS), "the first write holds the writer")
            val second = launch(Dispatchers.Default) { store.savePreference("compat.finish.second", "2") }
            delay(50) // the second write is waiting for the writer
            second.cancel()
            assertTrue(second.isCancelled)
            held.countDown()
            first.join()
            withTimeout(10_000) { second.join() }

            withTimeout(10_000) { while (store.loadPreference("compat.finish.second") == null) delay(5) }
            assertEquals("1", store.loadPreference("compat.finish.first"))
            assertEquals("2", store.loadPreference("compat.finish.second"), "the write whose caller went")
        } finally {
            store.closeForTest()
            root.deleteRecursively()
        }
    }
}
