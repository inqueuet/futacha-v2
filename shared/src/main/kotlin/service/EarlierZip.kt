package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.ContentDigest
import com.valoser.futacha.shared.util.ContentThere
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.readWaitingThroughEmptyReads
import com.valoser.futacha.shared.util.writeByteStreamReplacing
import com.valoser.futacha.shared.util.writeNewFile

/** What an archive's own list says one of its files holds. */
internal data class ZipEntryContent(val size: Long, val crc32: Long)

/** What is under the name a ZIP is about to take, so a poorer one never takes the place of a fuller one. */
internal sealed interface EarlierZip {
    data object None : EarlierZip

    /** A whole archive of [entries]; [seen] is the very file they were read from. */
    data class Holds(val entries: Map<String, ZipEntryContent>, val seen: ContentThere.Read) : EarlierZip

    /** There, or it cannot be told; what it holds is not known (another app's file, a cut one, a read that failed). */
    data object Unknown : EarlierZip

    /**
     * Whether an archive of [entries] may take its place: only one that holds every file the earlier one does, each with
     * the same content. A name alone is no proof: two pictures of other addresses can both be `1.jpg`, and a save of the
     * one took the place of the only copy of the other. The files named in [writtenAnew] are this app's own text, made
     * again by each save (the record, the page): for them the name is enough.
     */
    fun mayBeReplacedBy(entries: Map<String, ZipEntryContent>, writtenAnew: Set<String>): Boolean = when (this) {
        None -> true
        is Holds -> this.entries.all { (name, content) ->
            val now = entries[name]
            now != null && (now == content || name in writtenAnew)
        }
        Unknown -> false
    }
}

/** Ends the writing of an archive that must not take the place of the earlier one; it is then written under another name. */
internal class ZipWouldLoseEarlierEntriesException : Exception("the earlier archive holds media this one does not")

internal suspend fun FileSystem.earlierZip(location: SaveLocation, fileName: String): EarlierZip = when (presence(location, fileName)) {
    FilePresence.Missing -> EarlierZip.None
    is FilePresence.Unknown -> EarlierZip.Unknown
    FilePresence.Exists -> readByteStream(location, fileName) { source ->
        // Both from one read: the file whose list was judged is the one that may go.
        val count = ContentDigest.ContentCount()
        val entries = readZipEntries(object : FileReadSource {
            override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                source.read(bytes, offset, length).also { if (it > 0) count.add(bytes, offset, it) }
        })
        entries?.let { EarlierZip.Holds(it, ContentThere.Read(count.end())) }
    }.fold({ it ?: EarlierZip.Unknown }, { EarlierZip.Unknown })
}

/** A ZIP that took its name: where it is, and its size. */
internal class WrittenZip(val path: String, val byteSize: Long)

/**
 * Writes the ZIP `<stem>.zip` in [location], the one way every ZIP of this app takes its name. [fill] puts the files in
 * (it may run a second time, from the start). An earlier ZIP of the name is replaced only by one that holds all it holds
 * ([EarlierZip.mayBeReplacedBy]), and only once the new one is whole; else the new one goes beside it, `<stem>_2.zip`
 * and on. Whatever fails or is cancelled leaves the earlier one as it was. The earlier one is read past once in pieces
 * of 64 KB, its last 1 MB kept while its list is read.
 */
internal suspend fun FileSystem.writeZipKeepingEarlier(
    location: SaveLocation,
    stem: String,
    writtenAnew: Set<String>,
    fill: suspend (StreamingStoredZipWriter) -> Unit,
): WrittenZip {
    val fileName = "$stem.zip"
    val earlier = earlierZip(location, fileName)
    var byteSize = 0L
    fun archive(mayGoThere: (Map<String, ZipEntryContent>) -> Boolean): suspend (FileWriteSink) -> Unit = { sink ->
        val zip = StreamingStoredZipWriter(sink)
        fill(zip)
        if (!mayGoThere(zip.contents())) throw ZipWouldLoseEarlierEntriesException()
        byteSize = zip.finish()
    }
    val replaced = when (earlier) {
        EarlierZip.None -> writeByteStreamReplacing(location, fileName, ContentThere.Missing, archive { true })
        is EarlierZip.Holds -> writeByteStreamReplacing(location, fileName, earlier.seen, archive { earlier.mayBeReplacedBy(it, writtenAnew) })
        EarlierZip.Unknown -> Result.failure(ZipWouldLoseEarlierEntriesException())
    }
    val poorer = generateSequence(replaced.exceptionOrNull()) { it.cause }.any { it is ZipWouldLoseEarlierEntriesException }
    val path = if (!poorer) replaced.getOrThrow() else {
        // Beside the earlier one, under a name of its own.
        writeNewFile(location, "", stem, "zip", (2..99).map { "${stem}_$it.zip" }, archive { true })
    }
    return WrittenZip(path, byteSize)
}

/**
 * The files of a ZIP and what each holds, read from the list at its end; null when that list is not found whole. The file goes past
 * through one buffer and only its last [ZIP_TAIL_BYTES] are kept (room for more entries than one thread has media).
 */
internal suspend fun readZipEntries(source: FileReadSource): Map<String, ZipEntryContent>? {
    val ring = ByteArray(ZIP_TAIL_BYTES)
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = readWaitingThroughEmptyReads { source.read(buffer, 0, buffer.size) }
        if (read < 0) break
        for (index in 0 until read) ring[((total + index) % ZIP_TAIL_BYTES).toInt()] = buffer[index]
        total += read
    }
    val from = (total - ZIP_TAIL_BYTES).coerceAtLeast(0)
    fun byteAt(offset: Long): Int = ring[(offset % ZIP_TAIL_BYTES).toInt()].toInt() and 0xff
    fun shortAt(offset: Long): Int = byteAt(offset) or (byteAt(offset + 1) shl 8)
    fun intAt(offset: Long): Long = shortAt(offset).toLong() or (shortAt(offset + 2).toLong() shl 16)
    // Without a comment, as every archive of this app is written: anything else is not known.
    val end = total - ZIP_END_BYTES
    if (end < from || intAt(end) != 0x06054b50L || shortAt(end + 20) != 0) return null
    val count = shortAt(end + 10)
    var at = intAt(end + 16)
    if (at < from || at + intAt(end + 12) != end) return null
    val entries = LinkedHashMap<String, ZipEntryContent>()
    repeat(count) {
        if (at + ZIP_CENTRAL_BYTES > end || intAt(at) != 0x02014b50L) return null
        val length = shortAt(at + 28)
        val next = at + ZIP_CENTRAL_BYTES + length + shortAt(at + 30) + shortAt(at + 32)
        if (next > end) return null
        val start = at + ZIP_CENTRAL_BYTES
        val name = ByteArray(length) { index -> byteAt(start + index).toByte() }.decodeToString()
        entries[name] = ZipEntryContent(size = intAt(at + 24), crc32 = intAt(at + 16))
        at = next
    }
    return entries.takeIf { at == end && it.size == count }
}

private const val ZIP_TAIL_BYTES = 1024 * 1024
private const val ZIP_END_BYTES = 22
private const val ZIP_CENTRAL_BYTES = 46
