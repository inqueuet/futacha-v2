package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Source
import okio.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The viewer's Exif numbers as written (rationals kept whole, each type by its own sign) and the head-only reads of an
 * image, which give the same start from a server that answers the Range (206) and one that ignores it (200, the whole
 * file), receiving at most the limit and a read buffer.
 */
class CompatExifNumbersAndHeadReadTest {
    private fun b(vararg values: Int): List<Byte> = values.map(Int::toByte)
    private fun le(value: Long): List<Byte> = (0 until 4).map { ((value ushr (8 * it)) and 0xFF).toByte() }

    /** A little-endian JPEG whose primary IFD holds the given rationals (tag, type 5 or 10, numerator, denominator). */
    private fun jpegWith(vararg rationals: List<Long>): ByteArray {
        val entries = rationals.size
        val dataStart = 8 + 2 + entries * 12 + 4
        val tiff = mutableListOf<Byte>().apply {
            addAll(b('I'.code, 'I'.code, 42, 0, 8, 0, 0, 0))
            addAll(b(entries, 0))
            rationals.forEachIndexed { i, (tag, type) ->
                addAll(b((tag and 0xFF).toInt(), (tag shr 8).toInt(), type.toInt(), 0, 1, 0, 0, 0))
                addAll(le((dataStart + i * 8).toLong()))
            }
            addAll(b(0, 0, 0, 0))
            rationals.forEach { (_, _, numerator, denominator) -> addAll(le(numerator)); addAll(le(denominator)) }
        }
        val exif = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) + tiff.toByteArray()
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(),
            ((exif.size + 2) shr 8).toByte(), (exif.size + 2).toByte()) + exif + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }

    private fun summaryOf(tag: Long, numerator: Long, denominator: Long, type: Long = 5): String =
        parseCompatExifSummary(jpegWith(listOf(tag, type, numerator, denominator)))

    @Test fun exposureIsAUnitFractionOnlyWhenItIsOne() {
        val exposure = 0x829AL
        listOf(
            Triple(3L, 2L, "露出時間: 1.5 秒"), Triple(4L, 5L, "露出時間: 0.8 秒"), Triple(1L, 125L, "露出時間: 1/125 秒"),
            Triple(10L, 1250L, "露出時間: 1/125 秒"), Triple(1L, 1L, "露出時間: 1 秒"), Triple(30L, 1L, "露出時間: 30 秒"),
            Triple(1L, 3L, "露出時間: 1/3 秒"), Triple(2L, 3L, "露出時間: 0.666667 秒"), Triple(13L, 10L, "露出時間: 1.3 秒"),
            Triple(1L, 8000L, "露出時間: 1/8000 秒"),
        ).forEach { (n, d, expected) -> assertEquals(expected, summaryOf(exposure, n, d), "$n/$d") }
    }

    @Test fun focalLengthAndApertureKeepTheirFraction() {
        assertEquals("焦点距離: 4.3 mm", summaryOf(0x920A, 43, 10))
        assertEquals("焦点距離: 50 mm", summaryOf(0x920A, 50, 1))
        assertEquals("焦点距離: 4.25 mm", summaryOf(0x920A, 17, 4))
        assertEquals("絞り値: f/2.8", summaryOf(0x829D, 28, 10))
        assertEquals("絞り値: f/1.8", summaryOf(0x829D, 18, 10))
    }

    /** RATIONAL is unsigned: 4294967295/1000000000 was a negative aperture. SRATIONAL keeps its sign. */
    @Test fun unsignedRationalsAreNeverNegativeAndAZeroDenominatorIsNoValue() {
        assertEquals("絞り値: f/4.29", summaryOf(0x829D, 0xFFFF_FFFFL, 1_000_000_000L))
        assertEquals("絞り値: f/4294967295", summaryOf(0x829D, 0xFFFF_FFFFL, 1L))
        assertEquals("なし", summaryOf(0x829D, 28, 0))
        assertEquals("なし", summaryOf(0x829D, 0xFFFF_FFFFL, 0))
        // A signed rational of -1/2 (written as two's complement).
        assertEquals("絞り値: f/-0.5", summaryOf(0x829D, 0xFFFF_FFFFL, 2L, type = 10))
    }

    /** A body of [size] bytes starting with [head], handed over as read and counted. */
    private class CountedBody(private val head: ByteArray, private val size: Long) : Source {
        var served = 0L
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (served >= size) return -1
            val n = minOf(byteCount, size - served, 8_192L)
            for (i in 0 until n) {
                val at = served + i
                sink.writeByte(if (at < head.size) head[at.toInt()].toInt() else 0x55)
            }
            served += n
            return n
        }
        override fun timeout() = Timeout.NONE
        override fun close() {}
    }

    private val limit = 1_048_576L

    @Test fun aServerThatIgnoresTheRangeGivesTheSameExifAsOneThatAnswersIt() = runBlocking {
        val jpeg = jpegWith(listOf(0x829AL, 5L, 1L, 125L))
        val whole = CountedBody(jpeg, 64 * limit)
        FakeHttp(HttpStack.OkHttp) { respondStream(whole, 200, mapOf("Content-Length" to (64 * limit).toString())) }.use { f ->
            assertEquals("露出時間: 1/125 秒", fetchCompatExifSummary(f.http, "https://may.2chan.net/b/src/1.jpg").getOrThrow())
        }
        assertTrue(whole.served <= limit + 2 * 65_536, "served ${whole.served}")
        val ranged = CountedBody(jpeg, limit)
        FakeHttp(HttpStack.OkHttp) { request ->
            assertEquals("bytes=0-${limit - 1}", request.header("Range"))
            respondStream(ranged, 206, mapOf("Content-Length" to limit.toString()))
        }.use { f ->
            assertEquals("露出時間: 1/125 秒", fetchCompatExifSummary(f.http, "https://may.2chan.net/b/src/1.jpg").getOrThrow())
        }
    }

    @Test fun anApngMarkerIsFoundTheSameFromA200AndA206() = runBlocking {
        fun chunk(type: String, payload: ByteArray = byteArrayOf()): ByteArray {
            val size = payload.size
            return byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) +
                type.encodeToByteArray() + payload + byteArrayOf(0, 0, 0, 0)
        }
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) +
            chunk("IHDR", ByteArray(13)) + chunk("acTL", ByteArray(8))
        for ((status, size) in listOf(200 to 64 * limit, 206 to limit)) {
            val body = CountedBody(png, size)
            FakeHttp(HttpStack.OkHttp) { respondStream(body, status, mapOf("Content-Length" to size.toString())) }.use { f ->
                assertTrue(fetchCompatApngMarker(f.http, "https://may.2chan.net/b/src/1.png").getOrThrow(), "status $status")
            }
            assertTrue(body.served <= limit + 2 * 65_536, "status $status served ${body.served}")
        }
    }
}
