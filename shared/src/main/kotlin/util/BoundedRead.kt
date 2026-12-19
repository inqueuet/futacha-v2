@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.withContext

/*
 * The one way to read a whole file whose size the app cannot vouch for: one it stored earlier and that may be
 * damaged, one the user or another app gave. The limit is part of the call, so a read cannot be written without one
 * (an architecture test refuses a whole-file read without a limit). The bytes come in pieces and the read stops at
 * the first piece over the limit, so a file larger than it said, or of unknown size, never fills the memory; a size
 * check before the read was a second step that a file growing in between got past.
 */

/** A read stopped at its limit: the file is larger than this reader accepts (taken for damaged or not ours). */
class ReadLimitExceededException(what: String, limitBytes: Long) :
    IOException("$what is larger than $limitBytes bytes")

/**
 * A read stopped because the reads of its piece of work together used up their [DecodeBudget]. The file itself may be
 * fine: keep it and read it another time, never take it for damaged.
 */
class DecodeBudgetExhaustedException(what: String) : IOException("$what: the memory set aside for this work is used up")

/**
 * The bytes the reads of one piece of work may hold together (the history's entries, read in parallel). Each read
 * takes its bytes from it before it holds them; a read that would go past it stops ([DecodeBudgetExhaustedException]). Made for one
 * piece of work and dropped with it.
 */
class DecodeBudget(limitBytes: Long) {
    private val left = AtomicLong(limitBytes)

    /** Takes [bytes]; false (nothing taken) when fewer are left. */
    fun take(bytes: Long): Boolean {
        while (true) {
            val now = left.get()
            if (bytes > now) return false
            if (left.compareAndSet(now, now - bytes)) return true
        }
    }

    val leftBytes: Long get() = left.get()
}

private const val BOUNDED_READ_PIECE = 64 * 1024

/**
 * Collects the pieces of one read, refusing a piece that takes it over [limitBytes] or over [budget].
 *
 * What it promises about memory (BoundedReadMemoryTest checks it in a small heap, around the sizes where an array
 * would grow): with a size told beforehand ([expectedBytes]) the array is made once, at that size, and handed out as
 * it is, so a file needs about its own size; with no size, or a file longer than it said, what comes is gathered into
 * pieces of [BOUNDED_READ_PIECE] each, filled before the next is made, and joined once at the end, the one copy checked
 * against [HeapHeadroom] first: at most twice the size and one piece. How small the reads are does not matter (a source
 * that gave one byte a time made an array for each byte, and 8 MiB ran out of a 192 MiB heap). It never grows an array
 * by copying it (each growth held the old and the new array; with the copy at the end a 96 MiB file needed 196 MiB).
 * A file shorter than it said is cut to its length, also checked first.
 */
private class BoundedBytes(
    private val what: String,
    private val limitBytes: Long,
    private val budget: DecodeBudget?,
    expectedBytes: Long?,
) {
    /** The array made for the told size; null when no size was told or the file went past it. */
    private var whole: ByteArray? = expectedBytes?.takeIf { it in 1..limitBytes && it <= Int.MAX_VALUE }?.let { told ->
        HeapHeadroom.require(told)
        ByteArray(told.toInt())
    }
    private var wholeFilled = 0
    /** Full pieces (the told-size array first, when the file went past it). */
    private val pieces = ArrayList<ByteArray>()
    /** The piece being filled, and how far. */
    private var tail: ByteArray? = null
    private var tailFilled = 0
    private var size = 0L

    /**
     * How much the next read may ask for: a piece, but never more than one byte past the limit, so a source longer than
     * the limit is read only one byte past it before it is refused (a source that hands out all it is asked for was read
     * a whole piece past it).
     */
    fun room(piece: ByteArray): Int = minOf(piece.size.toLong(), limitBytes - size + 1).toInt()

    fun add(piece: ByteArray, count: Int) {
        if (size + count > limitBytes) throw ReadLimitExceededException(what, limitBytes)
        if (budget != null && !budget.take(count.toLong())) throw DecodeBudgetExhaustedException(what)
        val array = whole
        if (array != null && pieces.isEmpty() && wholeFilled + count <= array.size) {
            piece.copyInto(array, wholeFilled, 0, count)
            wholeFilled += count
        } else {
            // Past the told size (or none told): what came so far stays where it is, the rest fills pieces.
            if (array != null && pieces.isEmpty()) pieces += array
            var from = 0
            while (from < count) {
                val filling = tail ?: run {
                    // Each new piece is asked for with the join it will need at the end (all that came so far, the
                    // piece, and the joined copy): memory already in use ran out before the join was ever asked for.
                    HeapHeadroom.require(size + from + 2L * BOUNDED_READ_PIECE)
                    ByteArray(BOUNDED_READ_PIECE).also { tail = it; tailFilled = 0 }
                }
                val length = minOf(count - from, filling.size - tailFilled)
                piece.copyInto(filling, tailFilled, from, from + length)
                tailFilled += length
                from += length
                if (tailFilled == filling.size) {
                    pieces += filling
                    tail = null
                }
            }
        }
        size += count
    }

    fun result(): ByteArray {
        val array = whole
        if (array != null && pieces.isEmpty()) {
            if (wholeFilled == array.size) return array
            HeapHeadroom.require(wholeFilled.toLong())
            return array.copyOf(wholeFilled)
        }
        HeapHeadroom.require(size)
        val joined = ByteArray(size.toInt())
        // Nothing more is made from here on (an iterator was, and was what ran out right after the joined array).
        var at = 0
        var index = 0
        while (index < pieces.size) {
            val part = pieces[index]
            // The told-size array is the first piece and holds only what was filled before the file went past it.
            val length = if (index == 0 && part === array) wholeFilled else part.size
            part.copyInto(joined, at, 0, length)
            at += length
            index++
        }
        tail?.copyInto(joined, at, 0, tailFilled)
        return joined
    }
}

private suspend fun FileReadSource.collect(into: BoundedBytes) {
    val piece = ByteArray(BOUNDED_READ_PIECE)
    while (true) {
        val count = readSome(piece, 0, into.room(piece))
        if (count < 0) return
        into.add(piece, count)
    }
}

/**
 * The whole file at [path], at most [maxBytes] of it (and of [budget]); a larger file fails with
 * [ReadLimitExceededException], one there is no memory for with [NotEnoughMemoryException]. Runs on the IO dispatcher
 * from the size look to the array handed back, so a caller on the main thread never makes or copies the array itself.
 */
suspend fun FileSystem.readBytesWithin(path: String, maxBytes: Long, budget: DecodeBudget? = null): Result<ByteArray> =
    withContext(AppDispatchers.io) {
        runSuspendCatchingPreservingCancellation {
            // A hint only (an early refusal, the array's first size): a size that cannot be looked up is not known, and
            // the read itself still stops past the limit. A failed look-up used to fail the whole read.
            val told = getFileSizeOrUnknown(path)
            if (told > maxBytes) throw ReadLimitExceededException(path, maxBytes)
            val collected = BoundedBytes(path, maxBytes, budget, told.takeIf { it > 0 })
            readByteStream(path) { source -> source.collect(collected) }.getOrThrow()
            collected.result()
        }
    }

/**
 * [readBytesWithin] of a file in a [SaveLocation]. While a replace of it is unfinished (a killed process, a rename
 * that failed after the earlier file went; see WriteJournal), the whole new file is read in its place: every reader of a
 * file in a location gets the earlier file or the whole new one, without knowing how it was written.
 */
suspend fun FileSystem.readBytesWithin(
    base: SaveLocation,
    relativePath: String,
    maxBytes: Long,
    budget: DecodeBudget? = null,
): Result<ByteArray> = withContext(AppDispatchers.io) {
    runSuspendCatchingPreservingCancellation {
        // Records that cannot be listed fail the read: read as none, the earlier content was read in place of a whole new one.
        val path = unfinishedReplacement(base, relativePath)
            ?.also { Logger.w("BoundedRead", "$relativePath is being replaced; read the whole new file $it") }
            ?: relativePath
        val told = getFileSizeOrUnknown(base, path) // a hint only, as above
        if (told > maxBytes) throw ReadLimitExceededException(relativePath, maxBytes)
        val collected = BoundedBytes(relativePath, maxBytes, budget, told.takeIf { it > 0 })
        readByteStream(base, path) { source -> source.collect(collected) }.getOrThrow()
        collected.result()
    }
}

/** [readBytesWithin] as UTF-8 text, decoded on the IO dispatcher too (a large text was decoded on the caller's thread). */
suspend fun FileSystem.readStringWithin(path: String, maxBytes: Long, budget: DecodeBudget? = null): Result<String> =
    withContext(AppDispatchers.io) { com.valoser.futacha.shared.util.resultCatching { readBytesWithin(path, maxBytes, budget).map { it.decodeToString() } }}

/** [readBytesWithin] of a file in a [SaveLocation], as UTF-8 text. */
suspend fun FileSystem.readStringWithin(
    base: SaveLocation,
    relativePath: String,
    maxBytes: Long,
    budget: DecodeBudget? = null,
): Result<String> = withContext(AppDispatchers.io) { com.valoser.futacha.shared.util.resultCatching {
    // Decoded on the IO dispatcher as well, not back on the caller's thread.
    readBytesWithin(base, relativePath, maxBytes, budget).map { it.decodeToString() }
}}

/** The rest of this stream, at most [maxBytes] of it; more fails with [ReadLimitExceededException]. Not closed here. */
fun InputStream.readBytesWithin(maxBytes: Long, what: String = "stream", expectedBytes: Long? = null): ByteArray {
    val collected = BoundedBytes(what, maxBytes, null, expectedBytes)
    val piece = ByteArray(BOUNDED_READ_PIECE)
    while (true) {
        // A stream that keeps giving nothing (against its contract) ends with a failure: the loop went on, never ending.
        val count = readBlockingWaitingThroughEmptyReads { read(piece, 0, collected.room(piece)) }
        if (count < 0) return collected.result()
        collected.add(piece, count)
    }
}

/** A plain file, whole, at most [maxBytes] of it (blocking: call it off the main thread). */
fun File.readBytesWithin(maxBytes: Long): ByteArray {
    if (length() > maxBytes) throw ReadLimitExceededException(name, maxBytes)
    return inputStream().use { it.readBytesWithin(maxBytes, name, expectedBytes = length().takeIf { it > 0 }) }
}

/** [File.readBytesWithin] as UTF-8 text. */
fun File.readTextWithin(maxBytes: Long): String = readBytesWithin(maxBytes).decodeToString()

/** Small files of the app's own (markers, stamps, notices): a few kilobytes at most. */
const val SMALL_STATE_FILE_MAX_BYTES = 64L * 1024L
