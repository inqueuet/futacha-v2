package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.HistoryArchiveManifest
import com.valoser.futacha.shared.model.HistoryArchivePayloadStatus
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.finishInterruptedWrites
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The history's archive written and read back with every file call disturbed in every way: failing (a write cut at one
 * byte, half, all but one), working and answering a failure, a cancel before and during it, the process killed at it,
 * and a second failure in what the first one started.
 *
 * - Export: the saved threads and the earlier archives stay as they were. A folder with a manifest is a whole archive
 *   (it is what an import offers), whatever the export answered; one without is removed, at once or by a later export.
 * - Import: the archive stays as it was. Every thread the index names has its files whole, those saved before are still
 *   there, and what the import says it restored is there after the next start.
 *
 * The export reads the saved threads' index, which the app keeps in the auto-save tables: it runs on them too. The
 * imported threads' index is index.json in the app.
 */
internal abstract class HistoryArchiveFaultSweep {
    /** Where the saved threads keep their index. */
    protected abstract val index: SweptSavedThreadIndex

    /** Whether each write is cut in every way at every step, or in one of them in turn. */
    protected open val everyCut = true

    protected enum class Fault {
        Fail, FailTwice, WorksAndFails,

        /** A call that worked and answered a failure, and the look that would have told so (or what follows it) failing too. */
        WorksAndFailsThenFails, CancelBefore, CancelWhile, Die;

        val twice: Boolean get() = this == FailTwice || this == WorksAndFailsThenFails
    }

    protected class Run<T>(
        val fs: FaultyFileSystem,
        /** What the work answered; null when it was cancelled or killed before it did. */
        val answer: Result<T>?,
        val fault: Fault,
        val where: String,
    )

    /** What an import leaves running (the folder it replaced is removed after the answer): over before anything is looked at. */
    private val cleanups = WatchedSavedThreadCleanups()

    @AfterTest fun endCleanups() = cleanups.close()

    protected val json = Json { ignoreUnknownKeys = true }
    protected val exportedAt = 1_779_753_600_000L

    protected fun <T> sweep(
        faults: Set<Fault>,
        seed: suspend (FaultyFileSystem) -> Unit,
        work: suspend (FaultyFileSystem) -> Result<T>,
        check: suspend (Run<T>) -> Unit,
    ) = runBlocking {
        suspend fun start(fs: FaultyFileSystem) {
            index.startRun(stepsOf(fs))
            seed(fs)
            cleanups.awaitAll()
            fs.resetCounting()
        }
        val probe = FaultyFileSystem().also { start(it) }
        work(probe).getOrThrow()
        cleanups.awaitAll()
        index.checkReached(probe.log.toList(), writes = false)
        val steps = probe.steps
        assertTrue(steps > 10, "the work made $steps file calls: ${probe.log}")
        val made = mutableMapOf<Fault, Int>()
        for (fault in faults) for (first in 1..steps) for (second in if (fault.twice) (first + 1)..(steps + 3) else first..first) {
            for (cut in if (everyCut && (fault == Fault.Fail || fault == Fault.Die)) FaultyFileSystem.Cut.entries else listOf(FaultyFileSystem.Cut.entries[(first + second) % 3])) {
                val fs = FaultyFileSystem()
                start(fs)
                fs.cut = cut
                fs.cutDelete = FaultyFileSystem.CutDelete.entries[(first + second) % 2]
                when (fault) {
                    Fault.Fail -> fs.failAt = first
                    Fault.FailTwice -> { fs.failAt = first; fs.failAlsoAt = second }
                    Fault.WorksAndFails -> fs.failAfterAt = first
                    Fault.WorksAndFailsThenFails -> { fs.failAfterAt = first; fs.failAlsoAt = second }
                    Fault.CancelBefore, Fault.CancelWhile -> { fs.cancelAt = first; fs.cancelLosesAnswer = fault == Fault.CancelWhile }
                    Fault.Die -> fs.dieAt = first
                }
                var answer: Result<T>? = null
                coroutineScope {
                    val running = async(start = CoroutineStart.LAZY) {
                        try {
                            answer = work(fs)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (@Suppress("TooGenericExceptionCaught") death: Throwable) {
                            if (!fs.dead) throw death
                        }
                    }
                    fs.cancelJob = running
                    try {
                        running.await()
                    } catch (_: CancellationException) {
                        // Cancelled as asked; the files are what is checked.
                    }
                }
                cleanups.awaitAll()
                val met = when (fault) {
                    Fault.Fail -> fs.failedOwnStep
                    Fault.FailTwice -> fs.failedAgain
                    // A call that only reads has nothing to have worked: it fails, as under Fail.
                    Fault.WorksAndFails -> FaultyFileSystem.Kind.FailedAfter in fs.faultsMade
                    Fault.WorksAndFailsThenFails -> FaultyFileSystem.Kind.FailedAfter in fs.faultsMade && fs.failedAgain
                    Fault.CancelBefore, Fault.CancelWhile -> fs.cancelled
                    Fault.Die -> fs.dead
                }
                val log = fs.log.toList()
                if (met) made.merge(fault, 1, Int::plus)
                if (fault == Fault.Die) { answer = null; fs.restart(); index.startProcess() }
                fs.resetCounting()
                fs.finishInterruptedWrites()
                val run = Run(fs, answer, fault, "$fault at $first${if (second != first) " and $second" else ""} (cut: $cut)")
                try {
                    check(run)
                } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
                    throw AssertionError("${run.where}: ${failure.message}; answered $answer; steps: $log", failure)
                }
            }
        }
        assertEquals(faults, made.keys, "every fault was made: $made")
    }

    // ---- what is saved and archived ----

    protected fun picture(id: String) = "picture of $id".encodeToByteArray()

    private fun metadata(id: String, storageId: String) = SavedThreadMetadata(
        threadId = id, boardId = "img", boardName = "虹裏 img", boardUrl = "https://may.2chan.net/b/",
        title = "thread $id", storageId = storageId, savedAt = 10_000L, expiresAtLabel = null,
        posts = listOf(SavedPost(
            id = id, order = 1, author = null, subject = null, timestamp = "now", messageHtml = "body",
            originalImageUrl = "https://example.com/src/$id.jpg", localImagePath = "src/$id.jpg",
            originalVideoUrl = null, localVideoPath = null, originalThumbnailUrl = null, localThumbnailPath = null
        )),
        totalSize = picture(id).size.toLong(), rawHtmlPath = "$id.htm"
    )

    protected suspend fun FaultyFileSystem.save(directory: String, id: String) {
        val storageId = "img__${id}_payload"
        writeString("$directory/$storageId/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), metadata(id, storageId))).getOrThrow()
        writeString("$directory/$storageId/$id.htm", "<html>$id</html>").getOrThrow()
        writeBytes("$directory/$storageId/src/$id.jpg", picture(id)).getOrThrow()
        SavedThreadRepository(this, baseDirectory = directory).addThreadToIndex(SavedThread(
            threadId = id, boardId = "img", boardName = "虹裏 img", title = "thread $id", storageId = storageId,
            thumbnailPath = null, savedAt = 10_000L, postCount = 1, imageCount = 1, videoCount = 0,
            totalSize = picture(id).size.toLong(), status = SaveStatus.COMPLETED
        ), startedAtMillis = Long.MAX_VALUE).getOrThrow()
    }

    private fun entry(id: String) = ThreadHistoryEntry(
        threadId = id, boardId = "img", title = "thread $id", titleImageUrl = "", boardName = "虹裏 img",
        boardUrl = "https://may.2chan.net/b/res/$id.htm", lastVisitedEpochMillis = 10_000L, replyCount = 1
    )

    protected suspend fun export(fs: FaultyFileSystem, at: Long) = exportHistoryArchive(
        fs, listOf(SavedThreadRepository(fs, baseDirectory = SOURCE)),
        HistoryArchiveExportRequest(archiveId = "history_$at", historyEntries = listOf(entry("1"), entry("2")), exportedAtEpochMillis = at)
    )

    protected fun Map<String, List<Byte>>.under(directory: String) = filterKeys { "/$directory/" in it }

    protected companion object {
        const val SOURCE = "autosaved_threads"
        const val DAY = 24L * 60 * 60 * 1000
    }
}

internal abstract class HistoryArchiveExportSweepCases : HistoryArchiveFaultSweep() {
    protected fun sweepExport(faults: Set<Fault>) {
        var before = emptyMap<String, List<Byte>>()
        val earlier = "$HISTORY_ARCHIVE_DIRECTORY/history_${exportedAt - 1}"
        val new = "$HISTORY_ARCHIVE_DIRECTORY/history_$exportedAt"
        val answers = mutableSetOf<Boolean?>()
        sweep(
            faults,
            seed = { fs ->
                fs.save(SOURCE, "1"); fs.save(SOURCE, "2")
                export(fs, exportedAt - 1).getOrThrow()
                // A killed export's folder, which this one sweeps.
                fs.writeString("$HISTORY_ARCHIVE_DIRECTORY/history_${exportedAt - DAY}/entries/x/1.htm", "cut").getOrThrow()
                before = fs.snapshot()
            },
            work = { fs -> export(fs, exportedAt) },
        ) { run ->
            answers += run.answer?.isSuccess
            val after = run.fs.snapshot()
            assertEquals(before.under(SOURCE), after.under(SOURCE), "the saved threads changed")
            assertEquals(before.under(earlier), after.under(earlier), "an earlier archive changed")
            val made = after.under(new)
            val manifest = made.entries.singleOrNull { it.key.endsWith("/$new/manifest.json") }?.value
            if (manifest != null) assertWhole(made, new, manifest)
            run.answer?.onSuccess { answer ->
                assertNotNull(manifest, "told as exported, and there is no manifest")
                // Three files a thread. One whose record could not be read has no list of them: told as one that failed.
                val unread = answer.manifest.entries.count { it.payloadStatus == HistoryArchivePayloadStatus.HISTORY_ONLY }
                val told = answer.copiedFileCount + answer.failedCopyCount
                assertTrue(told in (6 - 2 * unread)..6, "a file neither copied nor told as failed: $answer")
                assertTrue(answer.failedCopyCount >= unread, "a saved thread left out without a word: $answer")
                assertEquals(answer.manifest, json.decodeFromString(HistoryArchiveManifest.serializer(), manifest.toByteArray().decodeToString()))
            }
            // Not told as exported, with the clean-up undisturbed: nothing of it is left.
            if (run.answer?.isSuccess != true && run.fault != Fault.Die && !run.fault.twice) {
                assertEquals(emptySet(), made.keys, "left by an export that did not end")
            }
            // The next export, a day later, works and removes what a killed one left.
            val again = export(run.fs, exportedAt + DAY).getOrThrow()
            assertEquals(6 to 0, again.copiedFileCount to again.failedCopyCount, "$again")
            val later = run.fs.snapshot().under(HISTORY_ARCHIVE_DIRECTORY)
            val folders = later.keys.map { it.substringAfter("/$HISTORY_ARCHIVE_DIRECTORY/").substringBefore('/') }.toSet()
            assertEquals(emptyList(), folders.filter { folder -> later.keys.none { it.endsWith("/$folder/manifest.json") } }, "folders without a manifest")
        }
        assertTrue(true in answers, "some export with a fault still ended well: $answers")
    }

    private fun assertWhole(files: Map<String, List<Byte>>, directory: String, manifest: List<Byte>) {
        val read = json.decodeFromString(HistoryArchiveManifest.serializer(), manifest.toByteArray().decodeToString())
        for (entry in read.entries) for (file in entry.payloadFiles) {
            val bytes = files.entries.singleOrNull { it.key.endsWith("/$directory/${file.relativePath}") }?.value
            assertEquals(file.sizeBytes, bytes?.size?.toLong(), "the manifest names ${file.relativePath}")
            val id = entry.historyEntry.threadId
            if (file.relativePath.endsWith(".jpg")) assertEquals(picture(id).toList(), bytes)
        }
    }

    @Test fun anExportDisturbedAtAnyStepLeavesAWholeArchiveOrNone() =
        sweepExport(setOf(Fault.Fail, Fault.WorksAndFails, Fault.CancelBefore, Fault.CancelWhile, Fault.Die))

}

/** The export with the saved threads' index in index.json. */
internal class HistoryArchiveExportFaultSweepTest : HistoryArchiveExportSweepCases() {
    override val index = SweptIndexJson()

    // Every pair of steps: here only, a database for each of them takes minutes.
    @Test fun anExportFailingTwiceLeavesAWholeArchiveOrNone() = sweepExport(setOf(Fault.FailTwice, Fault.WorksAndFailsThenFails))
}

/** The same with the saved threads' index in the auto-save tables, their reads among the steps. */
@RunWith(RobolectricTestRunner::class)
internal class HistoryArchiveExportFaultSweepRoomTest : HistoryArchiveExportSweepCases() {
    override val index = SweptIndexTables("history-archive-export-sweep")
    override val everyCut = false

    @AfterTest fun closeTables() = index.close()
}

internal class HistoryArchiveImportFaultSweepTest : HistoryArchiveFaultSweep() {
    override val index = SweptIndexJson()

    private fun sweepImport(faults: Set<Fault>) {
        var before = emptyMap<String, List<Byte>>()
        val archive = "$HISTORY_ARCHIVE_DIRECTORY/history_$exportedAt"
        val answers = mutableSetOf<Boolean?>()
        sweep(
            faults,
            seed = { fs ->
                fs.save(SOURCE, "1"); fs.save(SOURCE, "2")
                val manifest = export(fs, exportedAt).getOrThrow().manifest
                // Thread 1 was imported before and is replaced; thread 9 has nothing to do with the archive.
                val first = manifest.entries.single { it.historyEntry.threadId == "1" }.snapshotId
                import(fs, archive, setOf(first)).getOrThrow()
                fs.save(IMPORTED_HISTORY_DIRECTORY, "9")
                before = fs.snapshot()
            },
            work = { fs -> import(fs, archive, null) },
        ) { run ->
            answers += run.answer?.isSuccess
            val after = run.fs.snapshot()
            assertEquals(before.under(HISTORY_ARCHIVE_DIRECTORY), after.under(HISTORY_ARCHIVE_DIRECTORY), "the archive changed")
            assertEquals(before.under(SOURCE), after.under(SOURCE), "the saved threads changed")
            // As a new process reads it.
            val repository = SavedThreadRepository(run.fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
            val listed = repository.getAllThreads().associateBy { it.threadId }
            for (id in listOf("1", "9")) assertEquals(SaveStatus.COMPLETED, listed[id]?.status, "thread $id, saved before")
            for ((id, thread) in listed) {
                val read = repository.loadThreadMetadata(id, thread.boardId).getOrThrow()
                assertEquals(thread.storageId, read.storageId)
                val picture = read.posts.single().localImagePath
                if (thread.status == SaveStatus.COMPLETED) assertNotNull(picture, "thread $id is told as complete")
                if (picture != null) {
                    assertEquals(picture(id).toList(), run.fs.readBytes("$IMPORTED_HISTORY_DIRECTORY/${thread.storageId}/$picture").getOrThrow().toList())
                }
            }
            // One that did not end well, with its clean-up undisturbed, leaves no folder of its own that no row names.
            if (run.fault != Fault.Die && !run.fault.twice) {
                val folders = { files: Map<String, List<Byte>> ->
                    files.under(IMPORTED_HISTORY_DIRECTORY).keys.map { it.substringAfter("/$IMPORTED_HISTORY_DIRECTORY/") }
                        .filter { '/' in it }.map { it.substringBefore('/') }.toSet()
                }
                assertEquals(emptySet(), folders(after) - folders(before) - listed.values.mapNotNull { it.storageId }.toSet(), "folders no row names")
            }
            run.answer?.onSuccess { answer ->
                for (restored in answer.importedHistoryEntries) {
                    if (restored.hasAutoSave) assertNotNull(listed[restored.threadId], "told as saved: thread ${restored.threadId}")
                }
            }
            // Said again, it brings in everything.
            val again = import(run.fs, archive, null).getOrThrow()
            assertEquals(2, again.restoredPayloadCount, "$again")
        }
        assertTrue(true in answers, "some import with a fault still ended well: $answers")
    }

    private suspend fun import(fs: FaultyFileSystem, archive: String, chosen: Set<String>?) = importHistoryArchive(
        fs, SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY),
        HistoryArchiveImportRequest(archive, selectedSnapshotIds = chosen)
    )

    @Test fun anImportFailingCancelledOrKilledAtAnyStepKeepsWhatWasSavedAndNamesOnlyWhatIsThere() =
        sweepImport(setOf(Fault.Fail, Fault.CancelBefore, Fault.CancelWhile, Fault.Die))

    @Test fun anImportFailingTwiceKeepsWhatWasSavedAndNamesOnlyWhatIsThere() =
        sweepImport(setOf(Fault.FailTwice, Fault.WorksAndFailsThenFails))

    /** The index written and its answer lost: the import must not remove the folder the index now names. */
    @Test fun anImportWhoseCallWorkedAndAnsweredAFailureNamesOnlyWhatIsThere() = sweepImport(setOf(Fault.WorksAndFails))
}
