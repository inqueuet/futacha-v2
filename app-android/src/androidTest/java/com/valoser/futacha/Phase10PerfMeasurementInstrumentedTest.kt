@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.valoser.futacha

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioManager
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.audio.voicevox.AndroidVoicePcmPlayer
import com.valoser.futacha.shared.media.analysis.AnalysisFrame
import com.valoser.futacha.shared.media.analysis.OpticalFlowTracker
import com.valoser.futacha.shared.media.edit.EditRaster
import com.valoser.futacha.shared.media.edit.EditRegion
import com.valoser.futacha.shared.media.edit.EditStyle
import com.valoser.futacha.shared.media.edit.IMAGE_EDIT_MAX_EDGE
import com.valoser.futacha.shared.media.edit.ImageEditDocument
import com.valoser.futacha.shared.media.edit.encodeImageEditJpeg
import com.valoser.futacha.shared.media.edit.renderImageEdit
import com.valoser.futacha.shared.media.video.model.MosaicBounds
import java.io.ByteArrayOutputStream
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 10-P: numbers only, no pass/fail thresholds (emulator timings swing). Not part of qualityGate; run by hand:
 * `adb -s emulator-5580 shell am instrument -w -e class com.valoser.futacha.Phase10PerfMeasurementInstrumentedTest
 * com.valoser.futacha.test/androidx.test.runner.AndroidJUnitRunner`. Each result is logged under the tag
 * "Phase10Perf" and sent as an instrumentation status line.
 */
class Phase10PerfMeasurementInstrumentedTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun report(name: String, values: List<Double>, unit: String, extra: String = "") {
        val sorted = values.sorted()
        val median = sorted[sorted.size / 2]
        val p90 = sorted[((sorted.size - 1) * 0.9).roundToInt()]
        val line = "$name n=${values.size} median=${"%.1f".format(median)}$unit p90=${"%.1f".format(p90)}$unit " +
            "min=${"%.1f".format(sorted.first())}$unit max=${"%.1f".format(sorted.last())}$unit $extra"
        Log.i("Phase10Perf", line)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "Phase10Perf $line\n") })
    }

    private fun usedHeapMb(): Double = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1048576.0 }

    /** 12 MP synthetic photo: decode to the editor's raster, one mosaic frame, export as JPEG (5 runs). */
    @Test fun imageEdit12Mp() = runBlocking {
        val source = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        Canvas(source).apply {
            val paint = Paint()
            for (i in 0 until 60) {
                paint.color = Color.rgb((i * 37) % 255, (i * 91) % 255, (i * 53) % 255)
                drawCircle((i * 263 % 4000).toFloat(), (i * 151 % 3000).toFloat(), 120f + i * 7, paint)
            }
        }
        val jpeg = ByteArrayOutputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 92, it); it.toByteArray() }
        source.recycle()
        val times = mutableListOf<Double>(); var peakHeap = 0.0; var peakNative = 0L
        val gcBefore = Debug.getRuntimeStat("art.gc.gc-count")
        repeat(5) {
            val started = SystemClock.elapsedRealtimeNanos()
            val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            val scale = min(1f, IMAGE_EDIT_MAX_EDGE.toFloat() / maxOf(decoded.width, decoded.height))
            val scaled = Bitmap.createScaledBitmap(decoded, (decoded.width * scale).roundToInt(), (decoded.height * scale).roundToInt(), true)
            decoded.recycle()
            val pixels = IntArray(scaled.width * scaled.height).also { scaled.getPixels(it, 0, scaled.width, 0, 0, scaled.width, scaled.height) }
            val raster = EditRaster(scaled.width, scaled.height, pixels); scaled.recycle()
            val edited = renderImageEdit(raster, ImageEditDocument(regions = listOf(EditRegion(id = 1, style = EditStyle.MOSAIC))))
            val out = encodeImageEditJpeg(edited)
            times += (SystemClock.elapsedRealtimeNanos() - started) / 1e6
            peakHeap = maxOf(peakHeap, usedHeapMb()); peakNative = maxOf(peakNative, Debug.getNativeHeapAllocatedSize())
            check(out.isNotEmpty())
        }
        val gc = (Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0) - (gcBefore?.toLongOrNull() ?: 0)
        report("imageEdit12Mp", times, "ms", "javaHeapPeak=${"%.0f".format(peakHeap)}MB nativeHeapPeak=${peakNative / 1048576}MB gc=$gc")
    }

    /** VOICEVOX output path: a 3 s clip through AndroidVoicePcmPlayer, 5 times; overhead = wall time - 3000 ms. */
    @Test fun voicePcmPlayerOverhead() = runBlocking {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        assertEquals("must stay muted", 0, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        val clip = wav(24_000 * 3)
        val player = AndroidVoicePcmPlayer(context)
        val overhead = mutableListOf<Double>()
        try {
            player.prepare {}
            repeat(5) {
                val started = SystemClock.elapsedRealtimeNanos()
                withTimeout(15_000) { player.play(clip) }
                overhead += (SystemClock.elapsedRealtimeNanos() - started) / 1e6 - 3000.0
            }
        } finally { player.close() }
        report("voicePcm3sOverhead", overhead, "ms")
    }

    /** Tracking pyramid (native LK): one 640x360 moving pattern, 120 steps; per-step time. */
    @Test fun trackingStep() {
        val w = 640; val h = 360
        fun frame(i: Int) = AnalysisFrame(i * 33_333L, w, h, ByteArray(0), ByteArray(w * h) { p ->
            val x = p % w + i * 2; val y = p / w + i
            (((x / 16) + (y / 16)) % 2 * 160 + (x * 7 + y * 3) % 60).toByte()
        })
        val times = mutableListOf<Double>()
        OpticalFlowTracker().use { tracker ->
            tracker.seed(frame(0), MosaicBounds(.5f, .5f, .2f, .2f))
            for (i in 1..120) {
                val f = frame(i)
                val started = SystemClock.elapsedRealtimeNanos()
                tracker.step(f)
                times += (SystemClock.elapsedRealtimeNanos() - started) / 1e6
            }
        }
        report("trackingStep640x360", times, "ms")
    }

    private fun wav(frames: Int): ByteArray = Buffer().apply {
        writeUtf8("RIFF"); writeIntLe(36 + frames * 2); writeUtf8("WAVEfmt "); writeIntLe(16)
        writeShortLe(1); writeShortLe(1); writeIntLe(24000); writeIntLe(48000)
        writeShortLe(2); writeShortLe(16); writeUtf8("data"); writeIntLe(frames * 2)
        repeat(frames) { writeShortLe(if (it % 24 < 12) 400 else -400) }
    }.readByteArray()
}
