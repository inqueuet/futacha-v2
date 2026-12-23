package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.StoredRewrite
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.util.JvmFileSystem
import com.valoser.futacha.shared.util.inTurn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ふたばー風's settings writes keep the order they were asked in: a page's plain write asked while an edit of the same
 * setting is reading it is written after the edit, not lost under it. Before, the edit held a Mutex made for its screen
 * and the page wrote around it, so the edit's write, made from the value read before, replaced the page's.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutaberPreferenceWritesOrderTest {
    @Test fun aWriteAskedWhileAnEditReadsIsWrittenAfterIt() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futaber-pref-order").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            store.savePreference(KEY, "before")
            val editReading = CompletableDeferred<Unit>()
            val letEditGoOn = CountDownLatch(1)
            val edited = CompletableDeferred<Unit>()
            val edit = futaberEditPreferenceThenAction(
                FutaberMediaServices(store, null, null, null), {}, emptyMap(), { _, _ -> }, com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(CoroutineScope(Dispatchers.Default)),
            )
            edit(KEY, { stored ->
                editReading.complete(Unit)
                letEditGoOn.await(5, TimeUnit.SECONDS)
                StoredRewrite.replacing("$stored+edited")
            }, { edited.complete(Unit) }, { edited.complete(Unit) })
            withTimeout(WAIT_MILLIS) { editReading.await() }
            // A page's own write of the same setting, asked now.
            val plain = async(Dispatchers.Default) { futaberPreferenceWrites.inTurn { store.savePreference(KEY, "page") } }
            Thread.sleep(200) // a write around the edit would have landed by now
            letEditGoOn.countDown()
            withTimeout(WAIT_MILLIS) { edited.await(); plain.await() }
            assertEquals("page", store.loadPreference(KEY))
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    private companion object {
        const val KEY = "compat.futaber.test.order"
        const val WAIT_MILLIS = 10_000L
    }
}
