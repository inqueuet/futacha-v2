@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(coil3.annotation.ExperimentalCoilApi::class)
package com.valoser.futacha.memory

import com.valoser.futacha.saveThreadSnapshotCountingPosts
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.state.classicstore.classicPostAttachmentContainer
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostScreen
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiProfileTheme
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.createFileSystem
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.network.NetworkFetcher
import coil3.network.okhttp.asNetworkClient
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiApp
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase 14 stage 1 (design 3-2, "メモリの記録"): opens and closes としあき(仮)'s viewer on a large photo 10 times, and its
 * post screen with a draft whose attachment is that photo 10 times (the draft's attachment is read back each time,
 * 12-B1), and records the memory of each round, measured the fixed way of the design:
 * - the values: `dumpsys meminfo <package>`'s TOTAL PSS, Java Heap, Native Heap and Graphics (KB);
 * - the base: on the gallery before the first round, after 5 s and one GC; every value is written as the increase from it;
 * - closed: each round, 5 s after closing and one GC;
 * - while open: from just before the tap until 2 s after the page is shown, every 0.25 s; the largest seen is written as
 *   "seen max" (only what this interval sees, not the true peak).
 * The record is lines `MEMORY|...` in logcat (tag MemoryRecord) and `files/memory-record/<name>.txt`. Numbers are not
 * judged here: stage 3 (12-B1) decides from them. It runs only when asked (`-e futacha.memoryRecord true`); the sweep
 * skips it.
 */
class MemoryRecordInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = "memory_record.db"
    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/100.htm"
    private val boardKey = compatBoardKey(boardUrl)
    private val tab = ClassicTab(compatTabKey(threadUrl), threadUrl, threadUrl, boardKey, "test board", "100", "Memory record",
        replyCount = 10, insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1, snapshotRevision = 1)
    private lateinit var store: AndroidCompatibilityStore
    private lateinit var client: FakeHttp
    private lateinit var loader: ImageLoader
    private val lines = mutableListOf<String>()

    @Before fun prepare() {
        assumeTrue("run with -e futacha.memoryRecord true", InstrumentationRegistry.getArguments().getString("futacha.memoryRecord") == "true")
        rule.activity.deleteDatabase(db)
        store = AndroidCompatibilityStore(rule.activity, databaseName = db)
        runBlocking {
            store.initialize(); store.upsertBoard(ClassicBoard(boardKey, "test board", boardUrl, boardUrl, 0)); store.openTab(tab)
            store.saveThreadSnapshotCountingPosts(ClassicThreadSnapshot(tab.key, 1, 1, posts = (1..10).map { number ->
                ClassicPostSnapshot(number - 1, "$number", timestamp = "", messageHtml = "body-$number",
                    imageUrl = "https://may.2chan.net/b/src/$number.jpg", thumbnailUrl = "https://may.2chan.net/b/thumb/${number}s.jpg")
            }))
        }
        val photo = largePhoto()
        val thumb = smallJpeg()
        client = FakeHttp(HttpStack.OkHttp) { request ->
            val bytes = if ("/src/" in request.encodedPath) photo else thumb
            respond(bytes, headers = mapOf("Content-Type" to "image/jpeg"))
        }
        loader = ImageLoader.Builder(rule.activity).diskCache(null).components {
            add(NetworkFetcher.Factory(networkClient = { client.okHttpClient!!.asNetworkClient() }))
        }.build()
    }

    @After fun cleanup() {
        if (!::store.isInitialized) return
        rule.runOnUiThread { rule.activity.setContent {} }; rule.waitForIdle()
        loader.shutdown()
        client.close()
        runBlocking { store.closeForTest() }
        rule.activity.deleteDatabase(db)
    }

    /**
     * A 4032x3024 photo-like JPEG (a phone camera's size), about the size Futaba accepts: noise over gradients, so it
     * does not compress to nothing. The same every run (fixed seed).
     */
    private fun largePhoto(): ByteArray {
        val bitmap = Bitmap.createBitmap(4032, 3024, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        val random = Random(14)
        for (y in 0 until 3024 step 8) for (x in 0 until 4032 step 8) {
            paint.color = Color.rgb((x * 255 / 4032 + random.nextInt(60)) % 256, (y * 255 / 3024 + random.nextInt(60)) % 256, random.nextInt(256))
            canvas.drawRect(x.toFloat(), y.toFloat(), x + 8f, y + 8f, paint)
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it); bitmap.recycle() }.toByteArray()
    }

    private fun smallJpeg(): ByteArray = ByteArrayOutputStream().also { output ->
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE); compress(Bitmap.CompressFormat.JPEG, 90, output); recycle() }
    }.toByteArray()

    private data class Memory(val total: Int, val java: Int, val native: Int, val graphics: Int) {
        operator fun minus(base: Memory) = Memory(total - base.total, java - base.java, native - base.native, graphics - base.graphics)
        override fun toString() = "total=$total java=$java native=$native graphics=$graphics"
    }

    /** `dumpsys meminfo` of this app's package, read from its App Summary (KB). */
    private fun memory(): Memory {
        val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        val text = shell("dumpsys meminfo $pkg")
        fun value(label: String) = Regex("""^\s*$label:\s+(\d+)""", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.toInt()
            ?: error("no $label in dumpsys meminfo")
        return Memory(value("TOTAL PSS"), value("Java Heap"), value("Native Heap"), value("Graphics"))
    }

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().decodeToString() }
    }

    /** 5 s, then one GC in this process (the app's), then the values. */
    private fun settled(): Memory {
        Thread.sleep(5_000)
        Runtime.getRuntime().gc(); System.runFinalization(); Runtime.getRuntime().gc()
        Thread.sleep(500)
        return memory()
    }

    /** 10 by default (the record); `-e futacha.memoryRounds N` repeats more, to see where a rise levels off. */
    private val rounds: Int
        get() = InstrumentationRegistry.getArguments().getString("futacha.memoryRounds")?.toIntOrNull() ?: 10

    private fun imageCache() = loader.memoryCache?.let { "image cache ${it.size / 1024}/${it.maxSize / 1024} KB" } ?: "no image cache"

    private fun record(line: String) {
        lines += line
        Log.i("MemoryRecord", "MEMORY|$line")
    }

    private fun save(name: String) {
        val dir = File(rule.activity.getExternalFilesDir(null), "memory-record").apply { mkdirs() }
        File(dir, "$name.txt").writeText(lines.joinToString("\n", postfix = "\n"))
    }

    /** Runs [open] while sampling every 0.25 s until 2 s after [shown] is true; returns the largest seen. */
    private fun sampledMax(open: () -> Unit, shown: () -> Boolean): Memory {
        val samples = java.util.Collections.synchronizedList(mutableListOf<Memory>())
        val running = AtomicBoolean(true)
        val sampler = Thread {
            while (running.get()) {
                runCatching { samples += memory() }
                Thread.sleep(250)
            }
        }.apply { start() }
        try {
            open()
            rule.waitUntil(20_000) { shown() }
            Thread.sleep(2_000)
        } finally {
            running.set(false)
            sampler.join(5_000)
        }
        val all = synchronized(samples) { samples.toList() }
        check(all.isNotEmpty()) { "no sample while open" }
        return Memory(all.maxOf { it.total }, all.maxOf { it.java }, all.maxOf { it.native }, all.maxOf { it.graphics })
    }

    @Test fun draftAttachmentOpenAndClose10Times() {
        val fs = createFileSystem(rule.activity)
        val board = ClassicBoard(boardKey, "test board", boardUrl, boardUrl, 0)
        val container = runBlocking {
            val locator = persistCompatPostAttachment(fs, tab.key, ImageData(largePhoto(), "photo.jpg")).getOrThrow()
            store.saveDraft(ClassicReplyDraft(tab.key, comment = "draft", attachmentUri = locator, updatedAtEpochMillis = 1))
            checkNotNull(classicPostAttachmentContainer(locator))
        }
        // Read back: the preview is there and its remove button is on (it is off while the attachment is read).
        val readBack = { rule.onAllNodes(hasContentDescription("添付削除") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        try {
            rule.setContent {}
            rule.waitForIdle()
            val base = settled()
            record("draft base $base (KB; values below are increases from it)")
            repeat(rounds) { round ->
                val max = sampledMax(
                    open = {
                        rule.runOnUiThread {
                            rule.activity.setContent {
                                CompositionLocalProvider(LocalFutachaImageLoader provides loader) { ToshiakiProfileTheme("mono") {
                                    ToshiakiPostScreen(tab, board, FakeBoardRepository(), store = store, preferences = emptyMap(), appVersion = "test",
                                        fileSystem = fs, onToolbarEdit = {}, onPostSent = {}, onBack = {})
                                } }
                            }
                        }
                    },
                    shown = readBack
                )
                rule.runOnUiThread { rule.activity.setContent {} }
                rule.waitForIdle()
                val closed = settled()
                record("draft round ${round + 1}: closed ${closed - base}; seen max ${max - base}")
            }
            save("draft")
        } finally {
            runBlocking { fs.deleteRecursively(container) }
        }
    }

    @Test fun viewerOpenAndClose10Times() {
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiApp(store, repository = null, httpClient = client.http, imageLoader = loader, catalogImageLoader = loader,
                        initialThreadDeepLink = threadUrl, onExitApplication = {})
                }
            }
        }
        rule.waitUntil(15_000) { rule.onAllNodesWithContentDescription("画像一覧").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("画像一覧").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("compat-gallery-item-1").fetchSemanticsNodes().isNotEmpty() }
        val base = settled()
        record("viewer base $base (KB; values below are increases from it)")
        repeat(rounds) { round ->
            val max = sampledMax(
                open = { rule.onNodeWithTag("compat-gallery-item-1").performClick() },
                shown = { rule.onAllNodesWithText("1/10").fetchSemanticsNodes().isNotEmpty() }
            )
            Espresso.pressBack()
            rule.waitUntil(10_000) { rule.onAllNodesWithTag("compat-gallery-item-1").fetchSemanticsNodes().isNotEmpty() }
            val closed = settled()
            record("viewer round ${round + 1}: closed ${closed - base}; seen max ${max - base}; ${imageCache()}")
        }
        // Not part of the record: whether what stayed after the rounds is the image memory cache (bounded by its size).
        loader.memoryCache?.clear()
        record("viewer after clearing the image memory cache: ${settled() - base}; ${imageCache()}")
        save("viewer")
    }
}
