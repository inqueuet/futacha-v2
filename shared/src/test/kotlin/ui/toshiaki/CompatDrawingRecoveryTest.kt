package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** L69: the drawing screen keeps what is drawn in a file, offered back only after it was lost. */
class CompatDrawingRecoveryTest {
    private val savedAt = 1_760_000_000_000L
    private val path = "private/compat_drawing_recovery_test/drawing.bin"

    private val snapshot = ToshiakiDrawingSnapshot(
        strokes = listOf(
            ToshiakiDrawingStroke(0xFF800000.toInt(), 9.5f, listOf(ToshiakiDrawingPoint(12.25f, 40f))),
            ToshiakiDrawingStroke(
                0xFF0791CC.toInt(), 3f,
                listOf(ToshiakiDrawingPoint(0f, 0f), ToshiakiDrawingPoint(343.9f, 134.5f), ToshiakiDrawingPoint(-2f, 140f))
            )
        ),
        mainBrush = ToshiakiDrawingBrush(0xFF7C3692, 25),
        subBrush = ToshiakiDrawingBrush(0xFFF0E0D6, 1),
        selectedBrushIndex = 1
    )

    private fun recovery(fs: InMemoryFileSystem) = ToshiakiDrawingRecovery(fs, path, now = { savedAt })

    @Test fun aKeptDrawingComesBackWhole() = runBlocking {
        val bytes = assertNotNull(encodeCompatDrawingRecovery(snapshot, savedAt))
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), decodeCompatDrawingRecovery(bytes))
        val fs = InMemoryFileSystem()
        val recovery = recovery(fs)
        recovery.keep(snapshot)
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), recovery.load())
        // Loading does not use it up: it stays until the screen discards it or keeps another drawing.
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), recovery.load())
        assertContentEquals(bytes, fs.readBytes(path).getOrThrow())
    }

    @Test fun anUnreadableFileIsDeletedAndNothingIsOffered() = runBlocking {
        val bytes = assertNotNull(encodeCompatDrawingRecovery(snapshot, savedAt))
        val broken = listOf(
            bytes.copyOf(bytes.size - 1),
            bytes + 0.toByte(),
            bytes.copyOf().also { it[0] = 'X'.code.toByte() },
            bytes.copyOf().also { it[4] = 2 },
            // The main brush's size (after magic, version, saved-at and its colour) out of range.
            bytes.copyOf().also { it[4 + 1 + 8 + 4] = 0 },
            // The selected brush.
            bytes.copyOf().also { it[4 + 1 + 8 + 5 + 5] = 2 },
            // The first stroke's width made NaN.
            bytes.copyOf().also { b -> nanAt(b, 4 + 1 + 8 + 5 + 5 + 1 + 4 + 4) },
            // A point made infinite.
            bytes.copyOf().also { b -> intAt(b, 4 + 1 + 8 + 5 + 5 + 1 + 4 + 12, Float.POSITIVE_INFINITY.toBits()) },
            // A stroke count far past what the file holds is refused before anything is allocated for it.
            bytes.copyOf().also { b -> intAt(b, 4 + 1 + 8 + 5 + 5 + 1, 100_000) },
            bytes.copyOf().also { b -> intAt(b, 4 + 1 + 8 + 5 + 5 + 1, 0) },
            bytes.copyOf().also { b -> intAt(b, 4 + 1 + 8 + 5 + 5 + 1 + 4 + 8, Int.MAX_VALUE) },
            ByteArray(0)
        )
        for ((index, candidate) in broken.withIndex()) {
            assertNull(decodeCompatDrawingRecovery(candidate), "case $index")
            val fs = InMemoryFileSystem()
            fs.writeBytes(path, candidate).getOrThrow()
            assertEquals(ToshiakiDrawingKept.Nothing, recovery(fs).load(), "case $index")
            assertFalse(fs.exists(path), "case $index: the unreadable file is deleted")
        }
    }

    @Test fun anEmptyDrawingOrOnePastTheLimitsIsNotKept() = runBlocking {
        assertNull(encodeCompatDrawingRecovery(snapshot.copy(strokes = emptyList()), savedAt))
        val point = listOf(ToshiakiDrawingPoint(1f, 1f))
        val tooManyStrokes = List(TOSHIAKI_DRAWING_MAX_STROKES + 1) { ToshiakiDrawingStroke(0, 3f, point) }
        assertNull(encodeCompatDrawingRecovery(snapshot.copy(strokes = tooManyStrokes), savedAt))
        val tooManyPoints = object : AbstractList<ToshiakiDrawingPoint>() {
            override val size: Int = (TOSHIAKI_DRAWING_MAX_POINTS + 1).toInt()
            override fun get(index: Int) = point[0]
        }
        assertNull(encodeCompatDrawingRecovery(snapshot.copy(strokes = listOf(ToshiakiDrawingStroke(0, 3f, tooManyPoints))), savedAt))
        // At the limit it is kept.
        val atLimit = List(TOSHIAKI_DRAWING_MAX_STROKES) { ToshiakiDrawingStroke(0, 3f, point) }
        val kept = assertNotNull(encodeCompatDrawingRecovery(snapshot.copy(strokes = atLimit), savedAt))
        assertEquals(atLimit, decodeCompatDrawingRecovery(kept)?.snapshot?.strokes)
        // One past the limits replaces an older kept drawing with nothing, not with the stale one.
        val fs = InMemoryFileSystem()
        val recovery = recovery(fs)
        recovery.keep(snapshot)
        recovery.keep(snapshot.copy(strokes = tooManyStrokes))
        assertEquals(ToshiakiDrawingKept.Nothing, recovery.load())
        assertFalse(fs.exists(path))
    }

    @Test fun aDiscardOrAnEmptyCanvasDeletesTheKeptDrawingInOrder() = runBlocking {
        val fs = InMemoryFileSystem()
        val recovery = recovery(fs)
        recovery.keep(snapshot)
        recovery.discard()
        assertEquals(ToshiakiDrawingKept.Nothing, recovery.load())
        assertFalse(fs.exists(path))
        recovery.keep(snapshot)
        recovery.keep(snapshot.copy(strokes = emptyList()))
        assertEquals(ToshiakiDrawingKept.Nothing, recovery.load())
        assertFalse(fs.exists(path))
        // A write handed over before a discard never comes back after it, and one after it does.
        recovery.discard()
        recovery.keep(snapshot)
        assertEquals(snapshot, (recovery.load() as ToshiakiDrawingRecovered).snapshot)
        // Another screen's recovery shares the order: its read waits for the write handed over before it.
        val later = snapshot.copy(selectedBrushIndex = 0)
        recovery.keep(later)
        assertEquals(later, (recovery(fs).load() as ToshiakiDrawingRecovered).snapshot)
        recovery.discard()
        assertEquals(ToshiakiDrawingKept.Nothing, recovery(fs).load())
        assertTrue(fs.listFiles("private/compat_drawing_recovery_test").isEmpty())
    }

    /** A file system whose next [failReads] reads and [failWrites] writes of [path] fail; everything else is [fs]. */
    private class FlakyFileSystem(private val fs: InMemoryFileSystem, private val path: String) :
        com.valoser.futacha.shared.util.FileSystem by fs {
        var failReads = 0
        var failWrites = 0
        var deletes = 0
        var failDeletes = 0
        override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
            if (path == this.path && failReads > 0) { failReads--; Result.failure(java.io.IOException("read failed once")) }
            else fs.readByteStream(path, block)
        override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> =
            if (path == this.path && failWrites > 0) { failWrites--; Result.failure(java.io.IOException("write failed once")) }
            else fs.writeBytes(path, bytes)
        override suspend fun delete(path: String): Result<Unit> {
            if (path == this.path) deletes++
            if (path == this.path && failDeletes > 0) { failDeletes--; return Result.failure(java.io.IOException("delete failed")) }
            return fs.delete(path)
        }
    }

    /** A read that fails for a moment is not a broken file; the drawing stays for the next read. */
    @Test fun aReadThatFailsOnceDeletesNothingAndTheNextReadRestores() = runBlocking {
        val fs = InMemoryFileSystem()
        val flaky = FlakyFileSystem(fs, path)
        val recovery = ToshiakiDrawingRecovery(flaky, path, now = { savedAt })
        recovery.keep(snapshot)
        flaky.failReads = 1
        assertEquals(ToshiakiDrawingKept.NotRead, recovery.load())
        assertEquals(0, flaky.deletes)
        assertTrue(fs.exists(path))
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), recovery.load())
    }

    /** After a read that failed, a new drawing, its screen going and a delete all leave the earlier drawing as it was. */
    @Test fun aKeptDrawingThatCouldNotBeReadIsNeitherWrittenOverNorDeleted() = runBlocking {
        val fs = InMemoryFileSystem()
        val flaky = FlakyFileSystem(fs, path)
        val recovery = ToshiakiDrawingRecovery(flaky, path, now = { savedAt })
        recovery.keep(snapshot)
        flaky.failReads = 1
        assertEquals(ToshiakiDrawingKept.NotRead, recovery.load())
        val keeper = ToshiakiDrawingKeeper(recovery).apply { leaveAlone() }
        assertFalse(keeper.keepIfChanged(other))
        assertFalse(keeper.keepIfChanged(empty))
        keeper.discard(other)
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), recovery.load())
        assertEquals(0, flaky.deletes)
    }

    /** A write that failed is forgotten by the keeper, so the next change (or the screen going) keeps it again. */
    @Test fun aWriteThatFailsIsNotTakenAsKept() = runBlocking {
        val fs = InMemoryFileSystem()
        val flaky = FlakyFileSystem(fs, path)
        val recovery = ToshiakiDrawingRecovery(flaky, path, now = { savedAt })
        val keeper = ToshiakiDrawingKeeper(recovery).apply { settle(empty) }
        flaky.failWrites = 2 // the write and its second try
        assertTrue(keeper.keepIfChanged(snapshot))
        assertEquals(ToshiakiDrawingKept.Nothing, recovery.load()) // waits for the queue: the write has failed by now
        assertTrue(keeper.keepIfChanged(snapshot))
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), recovery.load())
        assertFalse(keeper.keepIfChanged(snapshot))
    }

    private val empty = snapshot.copy(strokes = emptyList())
    private val other = snapshot.copy(strokes = snapshot.strokes.take(1))

    /** Writes wait at [hold] until it is opened; [writes] counts those that began. */
    private class HeldFileSystem(private val fs: InMemoryFileSystem) : com.valoser.futacha.shared.util.FileSystem by fs {
        val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
        val began = kotlinx.coroutines.CompletableDeferred<Unit>()
        var failWrites = 0
        override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> {
            began.complete(Unit)
            hold.await()
            if (failWrites > 0) { failWrites--; return Result.failure(java.io.IOException("write failed")) }
            return fs.writeBytes(path, bytes)
        }
    }

    private suspend fun heldStart(): Triple<HeldFileSystem, ToshiakiDrawingRecovery, ToshiakiDrawingKeeper> {
        val held = HeldFileSystem(InMemoryFileSystem())
        val recovery = ToshiakiDrawingRecovery(held, path, now = { savedAt })
        val keeper = ToshiakiDrawingKeeper(recovery).apply { settle(empty) }
        return Triple(held, recovery, keeper)
    }

    /** Drawn, then undone while the drawing's write is still under way: the empty canvas is what stays on file. */
    @Test fun undoingWhileTheWriteIsUnderWayKeepsTheUndoneCanvas() = runBlocking {
        val (held, recovery, keeper) = heldStart()
        assertTrue(keeper.keepIfChanged(snapshot))
        kotlinx.coroutines.withTimeout(5_000) { held.began.await() }
        // Back to the canvas the screen started with: queued after the write, not taken as already on file.
        assertTrue(keeper.keepIfChanged(empty))
        held.hold.complete(Unit)
        assertEquals(ToshiakiDrawingKept.Nothing, recovery.load())
        // The screen going with the empty canvas writes nothing more.
        assertFalse(keeper.keepIfChanged(empty))
    }

    /** A, B, C with B's write held: C is on file once the queue has caught up. */
    @Test fun aNewerDrawingHandedOverDuringAWriteEndsOnFile() = runBlocking {
        val (held, recovery, keeper) = heldStart()
        keeper.keepIfChanged(snapshot)
        kotlinx.coroutines.withTimeout(5_000) { held.began.await() }
        keeper.keepIfChanged(other)
        held.hold.complete(Unit)
        assertEquals(ToshiakiDrawingRecovered(other, savedAt), recovery.load())
        assertFalse(keeper.keepIfChanged(other))
    }

    /** Left on purpose while a write is under way: the delete comes after it, and the screen going keeps nothing. */
    @Test fun leavingOnPurposeDuringAWriteLeavesNothingOnFile() = runBlocking {
        val (held, recovery, keeper) = heldStart()
        keeper.keepIfChanged(snapshot)
        kotlinx.coroutines.withTimeout(5_000) { held.began.await() }
        keeper.discard(snapshot)
        held.hold.complete(Unit)
        assertEquals(ToshiakiDrawingKept.Nothing, recovery.load())
        assertFalse(keeper.keepIfChanged(snapshot))
    }

    /** An older write that fails late does not make the keeper forget a newer drawing handed over since. */
    @Test fun anOlderFailureArrivingLateLeavesTheNewerDrawingHandedOver() = runBlocking {
        val (held, recovery, keeper) = heldStart()
        held.failWrites = 1
        keeper.keepIfChanged(snapshot)
        kotlinx.coroutines.withTimeout(5_000) { held.began.await() }
        keeper.keepIfChanged(other)
        held.hold.complete(Unit)
        assertEquals(ToshiakiDrawingRecovered(other, savedAt), recovery.load())
        assertFalse(keeper.keepIfChanged(other))
    }

    /**
     * Handed over as the attachment is saved: a write that fails both tries is forgotten, so when the save fails too
     * and the screen goes, the drawing is written again.
     */
    @Test fun theKeepAsTheAttachmentIsSavedIsWrittenAgainAfterItFailed() = runBlocking {
        val fs = InMemoryFileSystem()
        val flaky = FlakyFileSystem(fs, path)
        val recovery = ToshiakiDrawingRecovery(flaky, path, now = { savedAt })
        val keeper = ToshiakiDrawingKeeper(recovery).apply { settle(empty) }
        flaky.failWrites = 2
        assertTrue(keeper.keepIfChanged(snapshot))
        assertEquals(ToshiakiDrawingKept.Nothing, recovery.load())
        // The save failed as well; the screen goes.
        assertTrue(keeper.keepIfChanged(snapshot))
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), recovery.load())
    }

    /** The keep handed over as a screen goes tries its write once more when the first one fails. */
    @Test fun theKeepAsTheScreenGoesTriesAFailedWriteAgain() = runBlocking {
        val fs = InMemoryFileSystem()
        val flaky = FlakyFileSystem(fs, path)
        val recovery = ToshiakiDrawingRecovery(flaky, path, now = { savedAt })
        flaky.failWrites = 1
        recovery.keep(snapshot)
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), recovery.load())
    }

    /** Thrown away while its file cannot be deleted: it is not offered again, and a drawing kept later is. */
    @Test fun aThrownAwayDrawingWhoseFileStaysIsNotOfferedAgain() = runBlocking {
        val fs = InMemoryFileSystem()
        val flaky = FlakyFileSystem(fs, path)
        var clock = savedAt
        val recovery = ToshiakiDrawingRecovery(flaky, path, now = { clock })
        recovery.keep(snapshot)
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), recovery.load())
        flaky.failDeletes = 3 // both tries of the discard, and the first try of the next look
        recovery.discard()
        assertEquals(ToshiakiDrawingKept.Nothing, recovery.load())
        assertFalse(fs.exists(path), "the next look deletes it")
        clock++
        recovery.keep(other)
        assertEquals(ToshiakiDrawingRecovered(other, savedAt + 1), recovery.load())
    }

    /** A storage that does not answer: the drawing screen goes on without the kept drawing, and leaves it alone. */
    @Test fun aReadThatDoesNotAnswerInTimeIsNotReadAndDeletesNothing() = runBlocking {
        val held = HeldFileSystem(InMemoryFileSystem())
        val recovery = ToshiakiDrawingRecovery(held, path, now = { savedAt }, readLimitMillis = 50)
        recovery.keep(snapshot)
        assertEquals(ToshiakiDrawingKept.NotRead, recovery.load())
        held.hold.complete(Unit)
        assertEquals(ToshiakiDrawingRecovered(snapshot, savedAt), ToshiakiDrawingRecovery(held, path, now = { savedAt }).load())
    }

    @Test fun theQuestionNamesTheStrokesAndWhenTheDrawingWasKept() {
        assertEquals(
            "前回の手書き（2筆・10/9 8:53）が保存されずに残っています\n復元しますか？",
            toshiakiDrawingRecoveryMessage(ToshiakiDrawingRecovered(snapshot, savedAt), TimeZone.UTC)
        )
        assertEquals(
            "前回の手書き（2筆・10/9 17:53）が保存されずに残っています\n復元しますか？",
            toshiakiDrawingRecoveryMessage(ToshiakiDrawingRecovered(snapshot, savedAt), TimeZone.of("Asia/Tokyo"))
        )
    }

    private fun intAt(bytes: ByteArray, offset: Int, value: Int) {
        for (i in 0 until 4) bytes[offset + i] = (value ushr (24 - 8 * i)).toByte()
    }

    private fun nanAt(bytes: ByteArray, offset: Int) = intAt(bytes, offset, Float.NaN.toBits())
}
