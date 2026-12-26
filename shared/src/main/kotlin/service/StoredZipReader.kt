@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.readWaitingThroughEmptyReads
import java.io.IOException

/** One file of a ZIP, read once: by [copyTo], or passed over. [size] and [crc32] are of what was read. */
internal class StoredZipEntryContent(private val input: StoredZipInput) {
    var size = 0L
        private set
    private val crc = java.util.zip.CRC32()
    val crc32: Long get() = crc.value
    private var whole = false

    suspend fun copyTo(sink: FileWriteSink) = readAll { bytes, length -> sink.write(bytes, 0, length) }

    internal suspend fun passOver() { if (!whole) readAll { _, _ -> } }

    /** The entry's blocks up to its last one, then the size and checksum the ZIP says it has. */
    private suspend fun readAll(into: suspend (ByteArray, Int) -> Unit) {
        check(!whole) { "an entry is read once" }
        val buffer = ByteArray(STORED_BLOCK_MAX_BYTES)
        do {
            val head = input.byte()
            if (head and 0b110 != 0) throw IOException("a compressed block")
            val length = input.short()
            if (input.short() != length.inv() and 0xffff) throw IOException("a broken block")
            input.fully(buffer, length)
            crc.update(buffer, 0, length)
            size += length
            if (length > 0) into(buffer, length)
        } while (head and 1 == 0)
        whole = true
        if (input.int() != DESCRIPTOR || input.int() != crc32) throw IOException("a broken entry")
        val _ = input.int() // the length with the blocks' heads
        if (input.int() != size) throw IOException("a broken entry")
    }

    private companion object {
        const val STORED_BLOCK_MAX_BYTES = 65_535
        const val DESCRIPTOR = 0x08074b50L
    }
}

/** The bytes of a ZIP in order, through one buffer of 64 KB. */
internal class StoredZipInput(private val source: FileReadSource) {
    private val buffer = ByteArray(64 * 1024)
    private var at = 0
    private var end = 0

    private suspend fun fill() {
        end = readWaitingThroughEmptyReads { source.read(buffer, 0, buffer.size) }
        at = 0
        if (end < 0) { end = 0; throw java.io.EOFException("the ZIP ends early") }
    }
    suspend fun byte(): Int {
        if (at == end) fill()
        return buffer[at++].toInt() and 0xff
    }
    suspend fun short(): Int = byte() or (byte() shl 8)
    suspend fun int(): Long = short().toLong() or (short().toLong() shl 16)
    suspend fun fully(into: ByteArray, length: Int) {
        var done = 0
        while (done < length) {
            if (at == end) fill()
            val count = minOf(length - done, end - at)
            buffer.copyInto(into, done, at, at + count)
            at += count
            done += count
        }
    }
}

/**
 * Goes through the files of a ZIP that [StreamingStoredZipWriter] wrote, in order and in one pass: [each] gets a file's
 * name and content, and says whether to go on. Memory: two buffers of 64 KB, whatever the ZIP's size. Any other form of
 * ZIP, a cut one or a broken file ends with an [IOException]; what was given before that was whole.
 */
internal suspend fun forEachStoredZipEntry(source: FileReadSource, each: suspend (name: String, content: StoredZipEntryContent) -> Boolean) {
    val input = StoredZipInput(source)
    while (true) {
        when (input.int()) {
            LOCAL_FILE -> Unit
            FILE_LIST, FILE_LIST_END -> return
            else -> throw IOException("not a ZIP of this app")
        }
        val _ = input.short() // version
        if (input.short() and SIZES_AFTER_THE_FILE == 0 || input.short() != DEFLATED) throw IOException("not a ZIP of this app")
        repeat(4) { val _ = input.int() } // time, checksum and sizes: after the file
        val nameLength = input.short()
        val extraLength = input.short()
        val name = ByteArray(nameLength).also { input.fully(it, nameLength) }.decodeToString()
        repeat(extraLength) { val _ = input.byte() }
        val content = StoredZipEntryContent(input)
        if (!each(name, content)) return
        content.passOver()
    }
}

private const val LOCAL_FILE = 0x04034b50L
private const val FILE_LIST = 0x02014b50L
private const val FILE_LIST_END = 0x06054b50L
private const val SIZES_AFTER_THE_FILE = 0x0008
private const val DEFLATED = 8
