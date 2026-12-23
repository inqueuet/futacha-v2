package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.service.SingleMediaSaveService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The viewer's save, share and save-to-a-place with the download held, the viewer closing (or not) before it ends: what
 * only the viewer can start (the share sheet, the document creator) is started 0 times once it has gone, the file is
 * kept, and the app's notice says it was saved and what was not done.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutaberSaveAfterViewerClosedTest {
    @get:org.junit.Rule val compose = androidx.compose.ui.test.junit4.v2.createComposeRule()

    /** The real holder: in the composition it has the screen's steps; once its screen leaves it has none. */
    @Test fun theViewerLeavingTakesItsStepsAway() {
        val root = java.nio.file.Files.createTempDirectory("futaber-viewer-steps").toFile()
        val store = com.valoser.futacha.shared.classic.androidCompatibilityStore(com.valoser.futacha.shared.util.JvmFileSystem(root))
        try {
            kotlinx.coroutines.runBlocking { store.initialize() }
            var shown by androidx.compose.runtime.mutableStateOf(true)
            var holder: FutaberMediaSaver? = null
            compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
                if (shown) holder = rememberFutaberMediaSaver(store, emptyMap(), null, null, "b", "1") {}
            }}
            compose.waitForIdle()
            assertTrue(holder!!.screenSteps != null && !holder!!.screenGone, "shown: the steps are there")
            shown = false
            compose.waitForIdle()
            assertEquals(null, holder!!.screenSteps)
            assertTrue(holder!!.screenGone)
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    private enum class Ask { Save, Share, Export }

    private class Run(val shares: Int, val exports: Int, val onScreen: List<String>, val onApp: List<String>, val files: List<String>)

    private fun run(ask: Ask, closeBeforeTheEnd: Boolean): Run {
        val fs = InMemoryFileSystem()
        val held = CountDownLatch(1)
        val asked = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var shares = 0
        var exports = 0
        val onScreen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val onApp = java.util.Collections.synchronizedList(mutableListOf<String>())
        FakeHttp(HttpStack.OkHttp) { request ->
            asked.countDown()
            check(held.await(10, TimeUnit.SECONDS)) { "the download was never let go" }
            val body = request.encodedPath.encodeToByteArray()
            respond(body, headers = mapOf("Content-Length" to body.size.toString(), "Content-Type" to "image/jpeg"))
        }.use { client ->
            val saver = FutaberMediaSaver().apply {
                this.scope = scope
                this.saver = SingleMediaSaveService(client.http, fs)
                this.fileSystem = fs
                withSaveDestination = { next -> next(SaveLocation.Path("manual")) }
                screenOnMessage = { onScreen += it }
                afterScreenGone = { onApp += it }
                screen(FutaberScreenSteps(share = { _, _, _ -> shares++ }, export = { _, _, done -> exports++; done(true) }))
            }
            val url = "https://may.2chan.net/b/src/1700000000000.jpg"
            when (ask) {
                Ask.Save -> saver.saveOrShare(url, shareAfterSave = false)
                Ask.Share -> saver.saveOrShare(url, shareAfterSave = true)
                Ask.Export -> saver.exportToProvider(url)
            }
            assertTrue(asked.await(10, TimeUnit.SECONDS), "the download started")
            if (closeBeforeTheEnd) saver.screen(null)
            held.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (saver.isSaving && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue(!saver.isSaving, "the save ended")
        }
        scope.cancel()
        return Run(shares, exports, onScreen.toList(), onApp.toList(), fs.allFilePaths().filter { it.endsWith(".jpg") })
    }

    @Test fun whatOnlyTheViewerCanStartIsNotStartedOnceItHasGone() {
        var cases = 0
        for (ask in Ask.entries) for (close in listOf(false, true)) {
            val r = run(ask, close)
            val label = "$ask, closed before the end: $close"
            assertEquals(1, r.files.size, "$label: the file is kept, ${r.files}")
            assertEquals(if (ask == Ask.Share && !close) 1 else 0, r.shares, "$label: share sheets")
            assertEquals(if (ask == Ask.Export && !close) 1 else 0, r.exports, "$label: document creators")
            val told = if (close) r.onApp else r.onScreen
            val expected = when {
                ask == Ask.Save -> "保存しました"
                ask == Ask.Share && close -> FUTABER_SAVED_NOT_SHARED_SCREEN_GONE
                ask == Ask.Export && close -> FUTABER_SAVED_NOT_EXPORTED_SCREEN_GONE
                ask == Ask.Export -> futaberExportResultMessage(true)
                else -> null
            }
            assertEquals(listOfNotNull(expected), told, label)
            if (close) assertEquals(emptyList(), r.onScreen, "$label: nothing told to a screen that has gone")
            cases++
        }
        assertEquals(6, cases)
    }
}
