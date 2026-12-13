package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.util.readBytesWithin
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

private const val TOSHIAKI_DRAWING_RECOVERY_TAG = "CompatDrawingRecovery"

/**
 * Where the drawing screen keeps what is drawn (L69: the strokes lived only in `remember`, so the app ending — closed by
 * the system in the background, a crash, a mode switch — lost them). One file in the app's own storage: one drawing
 * screen is open at a time, and whichever mode opens the next one is asked.
 */
internal const val TOSHIAKI_DRAWING_RECOVERY_PATH = "private/compat_drawing_recovery/drawing.bin"

/** How long the drawing screen waits after a change before it keeps the drawing. */
internal const val TOSHIAKI_DRAWING_RECOVERY_DELAY_MILLIS = 500L

// "FDRW", the version, saved-at, the main and sub brushes (colour, size), the selected brush and the stroke count; then
// per stroke its colour, width and point count followed by its points (x, y), big-endian, in the 344×135 reference space.
private val TOSHIAKI_DRAWING_RECOVERY_MAGIC = byteArrayOf(0x46, 0x44, 0x52, 0x57)
private const val TOSHIAKI_DRAWING_RECOVERY_VERSION = 1
private const val TOSHIAKI_DRAWING_RECOVERY_HEADER_BYTES = 4 + 1 + 8 + (4 + 1) * 2 + 1 + 4
private const val TOSHIAKI_DRAWING_RECOVERY_STROKE_BYTES = 4 + 4 + 4
private const val TOSHIAKI_DRAWING_RECOVERY_POINT_BYTES = 4 + 4
// The renderer's own limits, so whatever is kept can still be saved as the attachment.
private const val TOSHIAKI_DRAWING_RECOVERY_MAX_BYTES = TOSHIAKI_DRAWING_RECOVERY_HEADER_BYTES +
    TOSHIAKI_DRAWING_MAX_STROKES.toLong() * TOSHIAKI_DRAWING_RECOVERY_STROKE_BYTES +
    TOSHIAKI_DRAWING_MAX_POINTS * TOSHIAKI_DRAWING_RECOVERY_POINT_BYTES

/** What a drawing screen holds: the strokes in the reference space and the two brushes. */
internal data class ToshiakiDrawingSnapshot(
    val strokes: List<ToshiakiDrawingStroke>,
    val mainBrush: ToshiakiDrawingBrush,
    val subBrush: ToshiakiDrawingBrush,
    val selectedBrushIndex: Int
)

internal data class ToshiakiDrawingRecovered(
    val snapshot: ToshiakiDrawingSnapshot,
    val savedAtEpochMillis: Long
)

/** The question the next drawing screen asks about a kept drawing. */
internal fun toshiakiDrawingRecoveryMessage(
    recovered: ToshiakiDrawingRecovered,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    val local = Instant.fromEpochMilliseconds(recovered.savedAtEpochMillis).toLocalDateTime(timeZone)
    val time = "${local.month.ordinal + 1}/${local.day} ${local.hour}:${local.minute.toString().padStart(2, '0')}"
    return "前回の手書き（${recovered.snapshot.strokes.size}筆・$time）が保存されずに残っています\n復元しますか？"
}

/** Null for an empty drawing and one past the renderer's limits: there is nothing (that could be saved) to keep. */
internal fun encodeCompatDrawingRecovery(snapshot: ToshiakiDrawingSnapshot, savedAtEpochMillis: Long): ByteArray? {
    val strokes = snapshot.strokes
    if (strokes.isEmpty() || strokes.size > TOSHIAKI_DRAWING_MAX_STROKES) return null
    if (snapshot.selectedBrushIndex !in 0..1 || savedAtEpochMillis < 0) return null
    var points = 0L
    for (stroke in strokes) {
        if (stroke.points.isEmpty() || !stroke.widthPx.isFinite() || stroke.widthPx <= 0f) return null
        points += stroke.points.size
        if (points > TOSHIAKI_DRAWING_MAX_POINTS) return null
    }
    val output = ToshiakiDrawingRecoveryWriter(
        (TOSHIAKI_DRAWING_RECOVERY_HEADER_BYTES + strokes.size.toLong() * TOSHIAKI_DRAWING_RECOVERY_STROKE_BYTES +
            points * TOSHIAKI_DRAWING_RECOVERY_POINT_BYTES).toInt()
    )
    TOSHIAKI_DRAWING_RECOVERY_MAGIC.forEach { output.byte(it.toInt()) }
    output.byte(TOSHIAKI_DRAWING_RECOVERY_VERSION)
    output.long(savedAtEpochMillis)
    for (brush in listOf(snapshot.mainBrush, snapshot.subBrush)) {
        output.int(brush.colorArgb.toInt())
        output.byte(brush.logicalSize)
    }
    output.byte(snapshot.selectedBrushIndex)
    output.int(strokes.size)
    for (stroke in strokes) {
        output.int(stroke.colorArgb)
        output.float(stroke.widthPx)
        output.int(stroke.points.size)
        for (point in stroke.points) {
            if (!point.x.isFinite() || !point.y.isFinite()) return null
            output.float(point.x)
            output.float(point.y)
        }
    }
    return output.bytes
}

/** Null for anything that is not one whole file of this format: every count and value is checked before it is used. */
internal fun decodeCompatDrawingRecovery(bytes: ByteArray): ToshiakiDrawingRecovered? {
    if (bytes.size < TOSHIAKI_DRAWING_RECOVERY_HEADER_BYTES || bytes.size > TOSHIAKI_DRAWING_RECOVERY_MAX_BYTES) return null
    val input = ToshiakiDrawingRecoveryReader(bytes)
    if (TOSHIAKI_DRAWING_RECOVERY_MAGIC.any { input.byte() != (it.toInt() and 0xFF) }) return null
    if (input.byte() != TOSHIAKI_DRAWING_RECOVERY_VERSION) return null
    val savedAt = input.long()
    if (savedAt < 0) return null
    val mainBrush = input.brush() ?: return null
    val subBrush = input.brush() ?: return null
    val selected = input.byte()
    if (selected !in 0..1) return null
    val strokeCount = input.int()
    if (strokeCount !in 1..TOSHIAKI_DRAWING_MAX_STROKES) return null
    // Every count is checked against the bytes left before anything is allocated for it.
    if (input.remaining < strokeCount.toLong() * TOSHIAKI_DRAWING_RECOVERY_STROKE_BYTES) return null
    val strokes = ArrayList<ToshiakiDrawingStroke>(strokeCount)
    var totalPoints = 0L
    for (index in 0 until strokeCount) {
        val colour = input.int()
        val width = input.float()
        val pointCount = input.int()
        if (!width.isFinite() || width <= 0f || pointCount < 1) return null
        totalPoints += pointCount
        if (totalPoints > TOSHIAKI_DRAWING_MAX_POINTS) return null
        val following = (strokeCount - index - 1).toLong() * TOSHIAKI_DRAWING_RECOVERY_STROKE_BYTES
        if (input.remaining < pointCount.toLong() * TOSHIAKI_DRAWING_RECOVERY_POINT_BYTES + following) return null
        val points = ArrayList<ToshiakiDrawingPoint>(pointCount)
        repeat(pointCount) {
            val x = input.float()
            val y = input.float()
            if (!x.isFinite() || !y.isFinite()) return null
            points += ToshiakiDrawingPoint(x, y)
        }
        strokes += ToshiakiDrawingStroke(colour, width, points)
    }
    if (input.remaining != 0) return null
    return ToshiakiDrawingRecovered(ToshiakiDrawingSnapshot(strokes, mainBrush, subBrush, selected), savedAt)
}

private class ToshiakiDrawingRecoveryWriter(size: Int) {
    val bytes = ByteArray(size)
    private var offset = 0

    fun byte(value: Int) {
        bytes[offset++] = value.toByte()
    }

    fun int(value: Int) {
        for (shift in 24 downTo 0 step 8) byte(value ushr shift)
    }

    fun long(value: Long) {
        for (shift in 56 downTo 0 step 8) byte((value ushr shift).toInt())
    }

    fun float(value: Float) = int(value.toBits())
}

private class ToshiakiDrawingRecoveryReader(private val bytes: ByteArray) {
    private var offset = 0
    val remaining: Int get() = bytes.size - offset

    fun byte(): Int = bytes[offset++].toInt() and 0xFF

    fun int(): Int {
        var value = 0
        repeat(4) { value = (value shl 8) or byte() }
        return value
    }

    fun long(): Long {
        var value = 0L
        repeat(8) { value = (value shl 8) or byte().toLong() }
        return value
    }

    fun float(): Float = Float.fromBits(int())

    fun brush(): ToshiakiDrawingBrush? {
        val colour = int().toLong() and 0xFFFFFFFFL
        val size = byte()
        return if (size in TOSHIAKI_DRAWING_MIN_SIZE..TOSHIAKI_DRAWING_MAX_SIZE) ToshiakiDrawingBrush(colour, size) else null
    }
}

/**
 * The kept drawing of the drawing screens (L69). Reads, writes and deletes go through one queue that outlives the
 * screens, so a drawing written as a screen closes is there for the next screen's read, and a delete is never undone by
 * a write handed over before it.
 */
internal class ToshiakiDrawingRecovery(
    private val fileSystem: FileSystem,
    private val path: String = TOSHIAKI_DRAWING_RECOVERY_PATH,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    /**
     * The kept drawing, if any. A file whose bytes were read but are not a drawing (or whose size is past the limits)
     * is deleted, and nothing is asked about it. A read that fails leaves the file alone: it may work the next time.
     */
    suspend fun load(): ToshiakiDrawingRecovered? = ToshiakiDrawingRecoveryQueue.run { read() }

    /**
     * Keeps [snapshot] without waiting; an empty drawing (or one past the limits) deletes what was kept instead. The
     * write is tried [attempts] times, and [onDone] hears on the queue whether it is on disk. Nothing the caller does
     * afterwards (its coroutine being cancelled included) stops a write once it is handed over.
     */
    @Suppress("TooGenericExceptionCaught") // any failure of the write is told to onDone as not kept; a cancellation is rethrown
    fun keep(snapshot: ToshiakiDrawingSnapshot, attempts: Int = 2, onDone: (Boolean) -> Unit = {}) {
        val savedAt = now()
        ToshiakiDrawingRecoveryQueue.enqueue {
            val written = try {
                write(snapshot, savedAt, attempts)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Logger.e(TOSHIAKI_DRAWING_RECOVERY_TAG, "Failed to keep the drawing", failure)
                false
            }
            onDone(written)
        }
    }

    fun discard() {
        ToshiakiDrawingRecoveryQueue.enqueue { delete() }
    }

    private suspend fun write(snapshot: ToshiakiDrawingSnapshot, savedAt: Long, attempts: Int): Boolean {
        val bytes = encodeCompatDrawingRecovery(snapshot, savedAt) ?: return delete()
        repeat(attempts) { attempt ->
            val written = fileSystem.writeBytes(path, bytes)
            if (written.isSuccess) return true
            Logger.e(TOSHIAKI_DRAWING_RECOVERY_TAG, "Failed to keep the drawing (try ${attempt + 1} of $attempts)", written.exceptionOrNull())
        }
        return false
    }

    private suspend fun read(): ToshiakiDrawingRecovered? {
        if (!fileSystem.exists(path)) return null
        // Only the upper limit is judged from the size: a size that could not be read comes back as -1, and that alone
        // is no reason to delete. The lower limit is judged on the bytes actually read.
        val size = fileSystem.getFileSizeOrUnknown(path)
        if (size > TOSHIAKI_DRAWING_RECOVERY_MAX_BYTES) {
            Logger.w(TOSHIAKI_DRAWING_RECOVERY_TAG, "A kept drawing of $size bytes was deleted")
            delete()
            return null
        }
        val bytes = fileSystem.readBytesWithin(path, TOSHIAKI_DRAWING_RECOVERY_MAX_BYTES).getOrElse { failure ->
            Logger.e(TOSHIAKI_DRAWING_RECOVERY_TAG, "Could not read the kept drawing; it stays for the next read", failure)
            return null
        }
        val recovered = if (bytes.size in TOSHIAKI_DRAWING_RECOVERY_HEADER_BYTES..TOSHIAKI_DRAWING_RECOVERY_MAX_BYTES) {
            decodeCompatDrawingRecovery(bytes)
        } else {
            null
        }
        if (recovered == null) {
            Logger.w(TOSHIAKI_DRAWING_RECOVERY_TAG, "A kept drawing that is not a drawing was deleted")
            delete()
        }
        return recovered
    }

    private suspend fun delete(): Boolean {
        if (!fileSystem.exists(path)) return true
        return fileSystem.delete(path).onFailure {
            Logger.e(TOSHIAKI_DRAWING_RECOVERY_TAG, "Failed to delete the kept drawing", it)
        }.isSuccess
    }
}

/**
 * What a drawing screen has handed to the kept-drawing queue, in the queue's order: the drawing that is on file once
 * the queue has caught up. A change is compared with it rather than with what has been confirmed, so a write still
 * under way is never mistaken for the drawing on file: undoing back to the drawing before it queues that one again,
 * after it. A write that fails forgets what was handed over (unless something newer has been handed over since), so
 * the next change, or the screen going, writes again.
 */
internal class ToshiakiDrawingKeeper(private val recovery: ToshiakiDrawingRecovery) {
    private var handed: ToshiakiDrawingSnapshot? = null
    private var generation = 0L

    /** Takes [snapshot] as the drawing on file without writing it (nothing was kept, or the kept one was restored). */
    @Synchronized
    fun settle(snapshot: ToshiakiDrawingSnapshot) {
        generation++
        handed = snapshot
    }

    /** Queues [snapshot] unless it is the drawing last handed over; true when it was queued. */
    @Synchronized
    fun keepIfChanged(snapshot: ToshiakiDrawingSnapshot, attempts: Int): Boolean {
        if (snapshot == handed) return false
        handed = snapshot
        val mine = ++generation
        recovery.keep(snapshot, attempts) { written -> if (!written) forget(mine) }
        return true
    }

    /** Deletes the kept drawing; [current] counts as on file, so the screen going does not keep it again. */
    @Synchronized
    fun discard(current: ToshiakiDrawingSnapshot) {
        settle(current)
        recovery.discard()
    }

    @Synchronized
    private fun forget(failed: Long) {
        if (generation == failed) handed = null
    }
}

/** One queue for every kept-drawing read, write and delete, outliving the screens (as FutachaDraftWriter does for drafts). */
private object ToshiakiDrawingRecoveryQueue {
    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.io)
    private val tasks = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (task in tasks) {
                try {
                    task()
                } catch (cancelled: CancellationException) {
                    Logger.e(TOSHIAKI_DRAWING_RECOVERY_TAG, "A kept-drawing task was cancelled", cancelled)
                } catch (failure: Throwable) {
                    Logger.e(TOSHIAKI_DRAWING_RECOVERY_TAG, "A kept-drawing task failed", failure)
                }
            }
        }
    }

    fun enqueue(task: suspend () -> Unit) {
        tasks.trySend(task)
    }

    suspend fun <T> run(block: suspend () -> T): T {
        val result = CompletableDeferred<T>()
        enqueue {
            try {
                result.complete(block())
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            }
        }
        return result.await()
    }
}
