@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.valoser.futacha

import android.media.MediaMetadataRetriever
import com.valoser.futacha.shared.ui.image.RemoteVideoRangeSource
import com.valoser.futacha.testing.video.VideoEditFixtures
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * All HTTP is faked in memory. No network request, playback, or posting. 2026-12-09: the source reads through an
 * OkHttpClient (the app's image client in the app); here a client whose only interceptor answers each range.
 */
class RemoteVideoRangeSourceInstrumentedTest {
    private fun client(bytes: ByteArray, ranges: MutableList<LongRange>): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()
            val parts = request.header("Range")!!.removePrefix("bytes=").split('-')
            val range = parts[0].toLong()..minOf(parts[1].toLong(), bytes.lastIndex.toLong())
            ranges += range
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
                .header("Content-Range", "bytes ${range.first}-${range.last}/${bytes.size}")
                .body(bytes.copyOfRange(range.first.toInt(), range.last.toInt() + 1).toResponseBody())
                .build()
        })
        .build()

    @Test fun actualRetrieverDecodesTheFixtureThroughTheRangeSource() {
        val bytes = VideoEditFixtures.bytes("landscape")
        val ranges = mutableListOf<LongRange>()
        RemoteVideoRangeSource("https://example.invalid/video.mp4", null, client(bytes, ranges)).use { source ->
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(source)
                val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                assertNotNull(frame)
                assertTrue(frame!!.width > 0)
                frame.recycle()
                assertTrue(ranges.isNotEmpty())
                assertTrue(ranges.all { it.last - it.first + 1 <= 262_144 })
            } finally { retriever.release() }
        }
    }

    @Test fun randomReadsCancelAndExpireWithoutOpeningAnotherConnection() {
        val bytes = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val ranges = mutableListOf<LongRange>()
        val job = Job()
        var now = 0L
        RemoteVideoRangeSource("https://example.invalid/video.mp4", job, client(bytes, ranges), { now }).use { source ->
            val out = ByteArray(20)
            assertEquals(20, source.readAt(700_000, out, 0, out.size))
            assertArrayEquals(bytes.copyOfRange(700_000, 700_020), out)
            assertEquals(1, ranges.size)
            job.cancel()
            assertThrows(IOException::class.java) { source.readAt(0, out, 0, 1) }
            assertEquals(1, ranges.size)
        }
        RemoteVideoRangeSource("https://example.invalid/video.mp4", null, client(bytes, ranges), { now }).use { source ->
            now = 20_001
            assertThrows(IOException::class.java) { source.readAt(0, ByteArray(1), 0, 1) }
            assertEquals(1, ranges.size)
        }
    }

    @Test fun totalTransferredBytesStayBoundedAcrossRandomReads() {
        val bytes = ByteArray(17 * 1024 * 1024)
        val ranges = mutableListOf<LongRange>()
        RemoteVideoRangeSource("https://example.invalid/video.mp4", null, client(bytes, ranges)).use { source ->
            val out = ByteArray(1)
            repeat(64) { assertEquals(1, source.readAt(it * 262_144L, out, 0, 1)) }
            assertThrows(IOException::class.java) { source.readAt(64 * 262_144L, out, 0, 1) }
        }
    }
}
