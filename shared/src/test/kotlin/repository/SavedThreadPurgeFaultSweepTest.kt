package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The deletion of every saved thread ([SavedThreadRepository.purgeAllStorage]) against a failure, a kill, and a failure
 * followed by a kill at every pair of its steps, starting from saved threads that are there (indexed, and one folder the
 * index does not list). Checked on the files and the index themselves after the next start, never on the answer:
 * - once the purge's record is on disk, every thread it listed stays deleted (neither listed nor read) and its folder
 *   goes, whatever the index still said when the process died;
 * - with no record on disk, either nothing was destroyed (every thread is listed and read as before) or all of it went;
 * - a thread saved again after the next start, and indexed, is kept and shown, also after one more start.
 */
internal abstract class SavedThreadPurgeFaultSweepCases {
    protected abstract val index: SweptSavedThreadIndex

    /** The folders the saves of a seed replaced are removed after their answer: over before the steps are counted. */
    private val cleanups = WatchedSavedThreadCleanups()

    @kotlin.test.AfterTest fun endCleanups() = cleanups.close()

    private val json = Json { ignoreUnknownKeys = true }
    private val root = "autosaved_threads"
    private val marker = "private/.autosaved_threads.purge-cutoff"
    private val indexed = listOf("1", "2", "3")
    private val orphan = "9"

    private fun storageIdOf(threadId: String) = buildThreadStorageId("b", threadId)

    /** A new object over the same files: a new process, with no purge state in memory. */
    private fun process(fs: FileSystem): SavedThreadRepository {
        index.startProcess()
        return SavedThreadRepository(object : FileSystem by fs {}, root)
    }

    private suspend fun seed(fs: FaultyFileSystem, savedAt: Long = 100L) {
        index.startRun(stepsOf(fs))
        val repo = process(fs)
        (indexed + orphan).forEach { threadId ->
            val storageId = storageIdOf(threadId)
            fs.writeString("$root/$storageId/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), metadata(threadId, savedAt)))
                .getOrThrow()
            fs.writeString("$root/$storageId/media.bin", "old-$threadId").getOrThrow()
        }
        indexed.forEach { threadId ->
            repo.addThreadToIndex(thread(threadId, savedAt), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        }
        cleanups.awaitAll()
    }

    private suspend fun shown(repo: SavedThreadRepository, threadId: String): Boolean =
        repo.loadThreadMetadata(threadId, "b").isSuccess

    private suspend fun listed(repo: SavedThreadRepository): Set<String> =
        repo.getAllThreads().mapTo(HashSet()) { it.threadId }

    /** The step of a purge that writes its record, counted from a purge with no fault. */
    private suspend fun stepOfTheRecord(): Int {
        val fs = FaultyFileSystem()
        seed(fs)
        fs.resetCounting()
        process(fs).purgeAllStorage().getOrThrow()
        val line = fs.log.first { it.contains(" $marker") && (" writeBytes " in it || " writeString " in it) }
        return line.substringBefore(' ').toInt()
    }

    private suspend fun stepsOfAPurge(): Int {
        val fs = FaultyFileSystem()
        seed(fs)
        fs.resetCounting()
        process(fs).purgeAllStorage().getOrThrow()
        index.checkReached(fs.log.toList())
        return fs.steps
    }

    /** Checks the next start after a purge that ended (or died) as [how]. */
    private suspend fun checkTheNextStart(fs: FaultyFileSystem, how: String) {
        val recorded = fs.exists(marker)
        val next = process(fs)
        // The first read loads the record; the leftovers are deleted in the background.
        val readNow = (indexed + orphan).filter { shown(next, it) }
        val listedNow = runCatching { listed(next) }.getOrElse { fail("$how: the index cannot be read after the start: $it\npurge: $purgeLog\nstart: ${fs.log}") }
        if (recorded) {
            if (readNow.isNotEmpty() || listedNow.isNotEmpty()) {
                fail("$how: deleted threads came back after the start (read $readNow, listed $listedNow)\npurge: $purgeLog\nstart: ${fs.log}")
            }
            next.awaitInterruptedPurgeResume()
            (indexed + orphan).forEach { threadId ->
                assertTrue(!fs.exists("$root/${storageIdOf(threadId)}/media.bin"), "$how: the folder of $threadId stayed\npurge: $purgeLog\nstart: ${fs.log}")
            }
        } else {
            // With no record the purge either never began destroying or went through to its end.
            val files = (indexed + orphan).map { fs.exists("$root/${storageIdOf(it)}/media.bin") }
            val unchanged = readNow == indexed + orphan && listedNow == indexed.toSet() && files.all { it }
            val gone = readNow.isEmpty() && listedNow.isEmpty() && files.none { it }
            if (!unchanged && !gone) {
                fail("$how: with no record, part went (read $readNow, listed $listedNow, files $files)\npurge: $purgeLog\nstart: ${fs.log}")
            }
            if (unchanged) return
        }
        // Saved again into the same folder after the start: kept and shown, also by the start after.
        val again = indexed.first()
        fs.writeString("$root/${storageIdOf(again)}/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), metadata(again, 100L)))
            .getOrThrow()
        next.addThreadToIndex(thread(again, 100L), startedAtMillis = Long.MAX_VALUE).getOrThrow()
        assertTrue(shown(next, again), "$how: the thread saved again is not shown")
        val after = process(fs)
        assertTrue(shown(after, again), "$how: the thread saved again is not shown after one more start\npurge: $purgeLog\nstart: ${fs.log}")
        after.awaitInterruptedPurgeResume()
        assertTrue(shown(after, again), "$how: a later start deleted the thread saved again\npurge: $purgeLog\nstart: ${fs.log}")
        assertEquals(setOf(again), listed(after), how)
    }

    /** What the purge did, step by step, for a failing case's message. */
    private var purgeLog: List<String> = emptyList()

    private suspend fun purgeUnder(fs: FaultyFileSystem): Result<Unit> {
        val repo = process(fs)
        val result = repo.purgeAllStorage()
        // A resume this process started is over before the next start gets the files.
        repo.awaitInterruptedPurgeResume()
        purgeLog = fs.log.toList()
        return result
    }

    @Test fun aKillAtEveryStepLeavesEitherNothingDoneOrEveryThreadDeleted() = runBlocking {
        val steps = stepsOfAPurge()
        var killed = 0
        for (dieAt in 1..steps) {
            val fs = FaultyFileSystem()
            seed(fs)
            fs.resetCounting()
            fs.dieAt = dieAt
            val _ = purgeUnder(fs) // reason: what is on disk is checked, not the answer
            if (fs.dead) killed++
            fs.restart()
            checkTheNextStart(fs, "killed at step $dieAt")
        }
        assertEquals(steps, killed, "every step was a kill")
    }

    @Test fun aFailureAtEveryStepLeavesEitherNothingDoneOrEveryThreadDeleted() = runBlocking {
        val steps = stepsOfAPurge()
        var failed = 0
        var done = 0
        for (failAt in 1..steps) {
            val fs = FaultyFileSystem()
            seed(fs)
            fs.resetCounting(failAt = failAt)
            val result = purgeUnder(fs)
            if (fs.failedOwnStep) failed++
            val same = process(fs)
            if (result.isSuccess) {
                done++
                assertTrue((indexed + orphan).none { shown(same, it) }, "failed at $failAt: a purge that said done left a thread")
            }
            fs.restart()
            checkTheNextStart(fs, "failed at step $failAt")
        }
        assertEquals(steps, failed, "every step was failed")
        assertTrue(done > 0, "some purge with a failed step still said done")
    }

    /** A failure the purge must stop at (the record not written), and a kill at every step after it. */
    @Test fun aFailureThenAKillAtEveryPairOfStepsLeavesEitherNothingDoneOrEveryThreadDeleted() = runBlocking {
        val steps = stepsOfAPurge()
        var pairs = 0
        for (failAt in 1..steps) {
            for (dieAt in failAt + 1..steps + 1) {
                val fs = FaultyFileSystem()
                seed(fs)
                fs.resetCounting(failAt = failAt)
                fs.dieAt = dieAt
                val _ = purgeUnder(fs) // reason: what is on disk is checked, not the answer
                if (fs.failedOwnStep && fs.dead) pairs++
                fs.restart()
                checkTheNextStart(fs, "failed at step $failAt, killed at step $dieAt")
            }
        }
        assertTrue(pairs > 0, "some pair made both its faults")
    }

    /**
     * After a kill that left the record, the next start's first use of the index is a save of another thread: it is kept,
     * and the threads the purge listed are neither listed beside it nor shown, also after one more start.
     */
    @Test fun aSaveThatIsTheFirstUseAfterAKillIsKeptAndTheDeletedStayDeleted() = runBlocking {
        val steps = stepsOfAPurge()
        var tried = 0
        for (dieAt in 1..steps) {
            val fs = FaultyFileSystem()
            seed(fs)
            fs.resetCounting()
            fs.dieAt = dieAt
            val _ = purgeUnder(fs) // reason: what is on disk is checked, not the answer
            fs.restart()
            if (!fs.exists(marker)) continue
            tried++
            val how = "killed at step $dieAt"
            val next = process(fs)
            fs.writeString("$root/${storageIdOf("5")}/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), metadata("5", 100L)))
                .getOrThrow()
            next.addThreadToIndex(thread("5", 100L), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            assertEquals(setOf("5"), listed(next), "$how\npurge: $purgeLog\nstart: ${fs.log}")
            assertTrue((indexed + orphan).none { shown(next, it) }, how)
            next.awaitInterruptedPurgeResume()
            val after = process(fs)
            assertEquals(setOf("5"), listed(after), "$how: after one more start")
            assertTrue(shown(after, "5"), how)
        }
        assertTrue(tried > 0, "some kill left the record")
    }

    /** The clock set back after the threads were saved: their later times do not keep them from the deletion. */
    @Test fun threadsSavedBeforeTheClockWasSetBackAreDeletedByAnInterruptedPurge() = runBlocking {
        val steps = stepsOfAPurge()
        val inAnHour = kotlin.time.Clock.System.now().toEpochMilliseconds() + 3_600_000L
        for (dieAt in 1..steps) {
            val fs = FaultyFileSystem()
            seed(fs, savedAt = inAnHour)
            fs.resetCounting()
            fs.dieAt = dieAt
            val _ = purgeUnder(fs) // reason: what is on disk is checked, not the answer
            fs.restart()
            if (!fs.exists(marker)) continue
            val next = process(fs)
            val readNow = (indexed + orphan).filter { shown(next, it) }
            assertTrue(readNow.isEmpty(), "killed at step $dieAt: threads saved with a later time came back: $readNow\npurge: $purgeLog\nstart: ${fs.log}")
            next.awaitInterruptedPurgeResume()
            (indexed + orphan).forEach { threadId ->
                assertTrue(!fs.exists("$root/${storageIdOf(threadId)}/media.bin"), "killed at step $dieAt: $threadId stayed")
            }
        }
    }

    /**
     * More folders than a fixed count: every one of them is recorded, so a kill leaves none of them served and the next
     * start deletes all of them.
     */
    @Test fun everyFolderOfAPurgeIsRecordedHoweverManyThereAre() = runBlocking {
        val fs = FaultyFileSystem()
        index.startRun(stepsOf(fs))
        val count = 20_002
        repeat(count) { index -> fs.writeString("$root/f$index/media.bin", "x").getOrThrow() }
        val last = "f${count - 1}"
        val failing = object : FileSystem by fs {
            override suspend fun deleteRecursively(path: String): Result<Unit> =
                if (path == root) Result.failure(java.io.IOException("storage failure")) else fs.deleteRecursively(path)
        }
        assertTrue(SavedThreadRepository(failing, root).purgeAllStorage().isFailure)
        val recorded = decodeSavedThreadPurgeMarker(fs.readString(marker).getOrThrow())!!
        assertEquals(count, recorded.leftovers.size)
        val next = process(fs)
        val _ = next.loadThreadMetadata("x", "b") // reason: only starts the resume
        next.awaitInterruptedPurgeResume()
        assertTrue(!fs.exists("$root/$last/media.bin"), "the folders past a fixed count stayed")
        assertTrue(!fs.exists(marker))
    }

    /**
     * Killed once the record was written, before the index was emptied: a start that cannot empty that index serves
     * none of its rows, and the next start that can deletes everything.
     */
    @Test fun aStartThatCannotEmptyTheIndexAKilledPurgeBeganWithServesNoneOfIt() = runBlocking {
        val record = stepOfTheRecord()
        val fs = FaultyFileSystem()
        seed(fs)
        fs.resetCounting()
        fs.dieAt = record + 1
        val _ = purgeUnder(fs) // reason: what is on disk is checked, not the answer
        assertTrue(purgeLog.getOrNull(record - 1).orEmpty().startsWith("$record writeBytes $marker"), "killed just after the record: $purgeLog")
        fs.restart()
        index.startProcess()
        val stuck = SavedThreadRepository(index.refusingWrites(fs, root), root)
        assertTrue((indexed + orphan).none { shown(stuck, it) }, "a row of the index the purge began with was served")
        assertTrue(runCatching { listed(stuck) }.getOrDefault(emptySet()).isEmpty(), "the index the purge began with was listed")
        checkTheNextStart(fs, "after a start that could not empty the index")
    }

    /** A record too long to read back is refused before anything is deleted, and the purge says it failed. */
    @Test fun aPurgeTooLargeToRecordDeletesNothing() = runBlocking {
        val fs = FaultyFileSystem()
        seed(fs)
        val repo = process(fs)
        repo.indexByteLimit = 16
        assertTrue(repo.purgeAllStorage().isFailure)
        assertTrue(!fs.exists(marker))
        val next = process(fs)
        assertEquals(indexed.toSet(), listed(next))
        assertTrue((indexed + orphan).all { shown(next, it) })
    }

    private fun thread(threadId: String, savedAt: Long) = SavedThread(
        threadId = threadId,
        boardId = "b",
        boardName = "board",
        title = "title-$threadId",
        storageId = storageIdOf(threadId),
        thumbnailPath = null,
        savedAt = savedAt,
        postCount = 1,
        imageCount = 0,
        videoCount = 0,
        totalSize = 10L,
        status = SaveStatus.COMPLETED
    )

    private fun metadata(threadId: String, savedAt: Long) = SavedThreadMetadata(
        threadId = threadId,
        boardId = "b",
        boardName = "board",
        boardUrl = "https://may.2chan.net/b/futaba.php",
        title = "title-$threadId",
        storageId = storageIdOf(threadId),
        savedAt = savedAt,
        expiresAtLabel = null,
        posts = listOf(
            SavedPost(
                id = "1", order = 1, author = null, subject = null, timestamp = "24/01/01(月)00:00:00",
                messageHtml = "body", originalImageUrl = null, localImagePath = null, originalVideoUrl = null,
                localVideoPath = null, originalThumbnailUrl = null, localThumbnailPath = null
            )
        ),
        totalSize = 10L
    )
}

/** The sweep with the index in index.json. */
internal class SavedThreadPurgeFaultSweepTest : SavedThreadPurgeFaultSweepCases() {
    override val index = SweptIndexJson()
}

/** The same sweep on the auto-save index tables, their steps failed and killed too. */
@RunWith(RobolectricTestRunner::class)
internal class SavedThreadPurgeFaultSweepRoomTest : SavedThreadPurgeFaultSweepCases() {
    override val index = SweptIndexTables("saved-thread-purge-sweep-room")

    @AfterTest fun closeTables() = index.close()
}
