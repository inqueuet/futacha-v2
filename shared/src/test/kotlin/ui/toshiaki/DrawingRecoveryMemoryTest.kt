package com.valoser.futacha.shared.ui.toshiaki

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The largest drawing that can be kept opens again in a small heap: its points as objects did not fit beside the file. */
class DrawingRecoveryMemoryTest {
    @Test fun theLargestDrawingIsKeptOpenedAndScaledInASmallHeap() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-Xmx64m", "-cp", System.getProperty("java.class.path"), DrawingRecoveryMemoryProbe::class.java.name)
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(2, TimeUnit.MINUTES), "the probe finished")
        assertEquals("opened $TOSHIAKI_DRAWING_MAX_POINTS", output.lines().firstOrNull { it.startsWith("opened") }, output)
    }
}

/** Runs in the child JVM: points as objects would not fit; the file and the plain numbers do. */
object DrawingRecoveryMemoryProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val opened = checkNotNull(decodeCompatDrawingRecovery(kept())) { "refused" }.snapshot.strokes
        val scaled = scaleCompatDrawingStrokesForReferencePng(opened, TOSHIAKI_DRAWING_OUTPUT_WIDTH_PX, TOSHIAKI_DRAWING_OUTPUT_HEIGHT_PX)
        println("opened ${scaled.sumOf { it.points.size.toLong() }}")
    }

    private fun kept(): ByteArray {
        val points = FloatArray(TOSHIAKI_DRAWING_MAX_POINTS.toInt() * 2) { it % 340f }
        val brush = ToshiakiDrawingBrush(TOSHIAKI_DRAWING_MAIN_COLOR_ARGB, TOSHIAKI_DRAWING_MAIN_SIZE)
        val drawing = ToshiakiDrawingSnapshot(listOf(ToshiakiDrawingStroke(0, 3f, ToshiakiStrokePoints(points))), brush, brush, 0)
        return checkNotNull(encodeCompatDrawingRecovery(drawing, 1L))
    }
}
