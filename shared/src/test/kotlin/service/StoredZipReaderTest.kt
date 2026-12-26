package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileWriteSink
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What the ZIP writer of this app wrote is read back whole, in one pass, and a cut or a foreign ZIP is refused. */
class StoredZipReaderTest {
    private class Bytes : FileWriteSink {
        val out = ByteArrayOutputStream()
        override suspend fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
    }

    /** Gives at most [step] bytes a read, with an empty one now and then. */
    private fun source(bytes: ByteArray, step: Int) = object : FileReadSource {
        var at = 0
        var reads = 0
        override suspend fun read(bytes_: ByteArray, offset: Int, length: Int): Int {
            if (++reads % 5 == 0) return 0
            if (at == bytes.size) return -1
            val count = minOf(step, length, bytes.size - at)
            bytes.copyInto(bytes_, offset, at, at + count)
            at += count
            return count
        }
    }

    private suspend fun zipOf(files: Map<String, ByteArray>): ByteArray = Bytes().also { sink ->
        val zip = StreamingStoredZipWriter(sink)
        for ((name, content) in files) {
            val input = content.inputStream()
            zip.writeEntry(name, Long.MAX_VALUE, verify = { _, _ -> }) { input.read(it) }
        }
        zip.finish()
    }.out.toByteArray()

    private suspend fun read(zip: ByteArray, step: Int, passOver: Set<String> = emptySet()): Map<String, ByteArray> = buildMap {
        forEachStoredZipEntry(source(zip, step)) { name, content ->
            if (name !in passOver) {
                val into = Bytes()
                content.copyTo(into)
                assertEquals(into.out.size().toLong(), content.size)
                put(name, into.out.toByteArray())
            }
            true
        }
    }

    // At the block's largest size (65535), the reader's buffer (65536), and on either side of both.
    private val files = listOf(0, 1, 65_534, 65_535, 65_536, 65_537, 131_070, 131_071, 200_000)
        .associate { "画像$it.jpg" to Random(it).nextBytes(it) }

    @Test fun everyFileComesBackAsItWasWritten() = runBlocking {
        val zip = zipOf(files)
        for (step in listOf(1_000, 65_535, 65_536, Int.MAX_VALUE)) {
            val held = read(zip, step)
            assertEquals(files.keys, held.keys)
            files.forEach { (name, content) -> assertContentEquals(content, held[name], "$name read $step at a time") }
        }
        val passedOver = files.keys.filterIndexed { index, _ -> index % 2 == 0 }.toSet()
        assertEquals(files.keys - passedOver, read(zip, 65_536, passedOver).keys)
    }

    @Test fun aCutZipGivesOnlyWholeFiles() = runBlocking {
        val small = mapOf("a.jpg" to "aaaa".encodeToByteArray(), "b.jpg" to "bbbbbb".encodeToByteArray())
        val zip = zipOf(small)
        for (length in 0 until zip.size) {
            val whole = mutableListOf<String>()
            try {
                forEachStoredZipEntry(source(zip.copyOf(length), 7)) { name, content ->
                    val into = Bytes()
                    content.copyTo(into)
                    assertContentEquals(small[name], into.out.toByteArray())
                    whole += name
                    true
                }
                assertEquals(small.keys.toList(), whole)
            } catch (_: IOException) {
                Unit // cut inside a file or its list
            }
        }
    }

    @Test fun aZipOfAnotherAppIsRefused() = runBlocking {
        val out = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("a.jpg")); zip.write(ByteArray(5_000) { 7 }); zip.closeEntry()
        }
        assertFailsWith<IOException> { read(out.toByteArray(), 65_536) }
        assertFailsWith<IOException> { read("no zip at all".encodeToByteArray(), 65_536) }
        Unit
    }
}
