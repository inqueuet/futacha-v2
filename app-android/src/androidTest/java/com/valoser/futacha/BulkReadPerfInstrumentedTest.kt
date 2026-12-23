package com.valoser.futacha

import android.content.Context
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.ftutter.ftutterZipSavedThread
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.ui.futaber.mht.FUTABER_MHT_DIRECTORY
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary
import com.valoser.futacha.shared.util.createFileSystem
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 11-12: the bulk reads 10-P left unmeasured (design 10-P: synthetic 50 and 200 saved threads). Numbers only, no
 * thresholds; run by hand like [PerfMeasurementInstrumentedTest]. Lines are logged under "Phase11Perf".
 */
class BulkReadPerfInstrumentedTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val fs by lazy { createFileSystem(context) }
    private val zipBase = SaveLocation.Path("phase11-perf-zip")

    @After fun cleanup() = runBlocking<Unit> {
        val _ = fs.deleteRecursively(FUTABER_MHT_DIRECTORY)
        val _ = fs.deleteRecursively("phase11-perf-zip")
    }

    private fun report(name: String, values: List<Double>, extra: String = "") {
        val sorted = values.sorted()
        val line = "$name n=${values.size} median=${"%.1f".format(sorted[sorted.size / 2])}ms " +
            "p90=${"%.1f".format(sorted[((sorted.size - 1) * 0.9).roundToInt()])}ms max=${"%.1f".format(sorted.last())}ms $extra"
        Log.i("Phase11Perf", line)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "Phase11Perf $line\n") })
    }

    private fun gcCount(): Long = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0L
    private fun usedHeapMb(): Double = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1048576.0 }

    private inline fun measure(name: String, runs: Int, block: () -> Unit) {
        val times = mutableListOf<Double>(); var peak = 0.0
        val gc = gcCount()
        repeat(runs) {
            val started = SystemClock.elapsedRealtimeNanos()
            block()
            times += (SystemClock.elapsedRealtimeNanos() - started) / 1e6
            peak = maxOf(peak, usedHeapMb())
        }
        report(name, times, "javaHeapPeak=${"%.0f".format(peak)}MB gc=${gcCount() - gc}")
    }

    /** A 200-post thread saved as MHT with 200 thumbnails, imported 50 and then 200 times; list() and open(). */
    @Test fun mhtListAndOpen() = runBlocking {
        val thumb = ByteArray(20 * 1024) { (it % 251).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() }
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            if (request.url.contains("/thumb/")) respond(thumb, 200, mapOf("Content-Type" to "image/jpeg")) else respond("", 404)
        }
        val board = BoardSummary("may27", "ねこ", "", "https://may.2chan.net/27/", "")
        val posts = (0 until 200).map { i ->
            Post("${1000 + i}", i, null, if (i == 0) "題" else null, "26/08/31(月)07:49:43", "ID:a$i",
                "本文 $i<br>" + "テキスト".repeat(20), "https://may.2chan.net/27/src/$i.jpg", "https://may.2chan.net/27/thumb/${i}s.jpg")
        }
        val page = ThreadPage(threadId = "1000", boardTitle = null, expiresAtLabel = null, deletedNotice = null, posts = posts)
        val library = FutaberMhtLibrary(fs, client.http)
        val saved = library.save(board, FutaberThreadRef("may27", "1000", "題", "", 200), page, fullImages = false,
            nowMillis = 1_790_000_000_000L).getOrThrow()
        val bytes = fs.readBytes(saved.entry.relativePath).getOrThrow()
        // Count the copies here instead of listing after every import: a list of 50 already takes ~2.5 s on the
        // x86_64 emulator, so listing each time made the setup quadratic and the shard ran past its 40 minutes (12-4).
        var copies = library.list().size
        for (count in listOf(50, 200)) {
            while (copies < count) {
                library.import(bytes, "copy-$copies.mht", 1_790_000_000_000L).getOrThrow()
                copies++
            }
            measure("mhtList$count fileBytes=${bytes.size}", 5) { assertEquals(count, runBlocking { library.list() }.size) }
        }
        val entry = library.list().first()
        measure("mhtOpen200posts", 5) { runBlocking { library.open(entry).getOrThrow() } }
    }

    /** Where 10-P's 12 MP image edit spends its time: decode, scale, pixels, render, encode (5 runs each). */
    @Test fun imageEditStages() = runBlocking {
        val source = android.graphics.Bitmap.createBitmap(4000, 3000, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(source).apply {
            val paint = android.graphics.Paint()
            for (i in 0 until 60) {
                paint.color = android.graphics.Color.rgb((i * 37) % 255, (i * 91) % 255, (i * 53) % 255)
                drawCircle((i * 263 % 4000).toFloat(), (i * 151 % 3000).toFloat(), 120f + i * 7, paint)
            }
        }
        val jpeg = java.io.ByteArrayOutputStream().use { source.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it); it.toByteArray() }
        source.recycle()
        val stages = linkedMapOf("decode" to mutableListOf<Double>(), "scale" to mutableListOf(), "pixels" to mutableListOf(),
            "render" to mutableListOf(), "encode" to mutableListOf())
        fun lap(name: String, started: Long): Long = SystemClock.elapsedRealtimeNanos().also { stages.getValue(name) += (it - started) / 1e6 }
        repeat(5) {
            var t = SystemClock.elapsedRealtimeNanos()
            val decoded = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            t = lap("decode", t)
            val scale = kotlin.math.min(1f, com.valoser.futacha.shared.media.edit.IMAGE_EDIT_MAX_EDGE.toFloat() / maxOf(decoded.width, decoded.height))
            val scaled = android.graphics.Bitmap.createScaledBitmap(decoded, (decoded.width * scale).roundToInt(), (decoded.height * scale).roundToInt(), true)
            decoded.recycle()
            t = lap("scale", t)
            val pixels = IntArray(scaled.width * scaled.height).also { scaled.getPixels(it, 0, scaled.width, 0, 0, scaled.width, scaled.height) }
            val raster = com.valoser.futacha.shared.media.edit.EditRaster(scaled.width, scaled.height, pixels); scaled.recycle()
            t = lap("pixels", t)
            val edited = com.valoser.futacha.shared.media.edit.renderImageEdit(raster, com.valoser.futacha.shared.media.edit.ImageEditDocument(
                regions = listOf(com.valoser.futacha.shared.media.edit.EditRegion(id = 1, style = com.valoser.futacha.shared.media.edit.EditStyle.MOSAIC))))
            t = lap("render", t)
            check(com.valoser.futacha.shared.media.edit.encodeImageEditJpeg(edited).isNotEmpty())
            lap("encode", t)
        }
        stages.forEach { (name, times) -> report("imageEditStage-$name", times) }
    }

    /** A saved thread with 50 and then 200 media files of 100 KiB, archived by ftutterZipSavedThread. */
    @Test fun zipSavedThread() = runBlocking {
        for (count in listOf(50, 200)) {
            val id = "zip-$count"
            val media = (1..count).map { "src/$it.jpg" }
            withContext(fs.saveBatchContext()) {
                media.forEachIndexed { index, path ->
                    fs.writeBytes(zipBase, "$id/$path", ByteArray(100 * 1024) { (index + it).toByte() }).getOrThrow()
                }
                val metadata = SavedThreadMetadata(
                    threadId = "1", boardId = "b", boardName = "board", boardUrl = "https://img.2chan.net/b/", title = "perf",
                    storageId = id, savedAt = 1, expiresAtLabel = null, totalSize = 0, rawHtmlPath = null,
                    posts = media.mapIndexed { index, path -> SavedPost("$index", index, null, null, "", "body", null, path, null, null, null, null) })
                fs.writeBytes(zipBase, "$id/metadata.json", Json.encodeToString(metadata).encodeToByteArray()).getOrThrow()
            }
            measure("zipSavedThread$count media=100KiB", 5) { runBlocking { ftutterZipSavedThread(fs, zipBase, id,
                com.valoser.futacha.shared.ui.ftutter.FtutterHtmlOptions(thumbnails = true, files = true, apu = true, zip = true),
                com.valoser.futacha.shared.service.ThreadSaveFiles(media.toSet(), com.valoser.futacha.shared.service.ThreadSaveHtmlOutcome.NotAsked), whenWritten = {}) } }
        }
    }
}
