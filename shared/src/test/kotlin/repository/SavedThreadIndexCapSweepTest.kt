package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import com.valoser.futacha.shared.state.room.savedthread.RoomSavedThreadIndexFixture
import com.valoser.futacha.shared.state.room.savedthread.toSavedThreadRow
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Whatever index an older or damaged build left, reading it past the entry cap deletes only folders of valid saves that
 * lost their place, never the save root, a folder an entry that is not valid names, or a valid save the cap keeps. The
 * number of valid saves is tried just below, at and above the cap, and the entries that are not valid or repeated are
 * put newest, oldest, and in the middle.
 */
internal abstract class SavedThreadIndexCapSweepCases {
    protected val cap = 4

    /** Leaves [threads] as the index an older or damaged build wrote, for repositories over [files]; the entries put. */
    protected abstract suspend fun leave(files: FileSystem, threads: List<SavedThread>): List<SavedThread>

    /** Whether the index itself is still kept for [files], asked of its store. */
    protected abstract suspend fun indexIsThere(files: FileSystem): Boolean

    /**
     * The saves reading keeps of [newestFirst]. index.json is cut at the cap as it is read (a longer one could not be
     * read again); the tables are read a row at a time and cut as a save is added (SavedThreadIndexLimitRoomTest).
     */
    protected open fun keptByReading(newestFirst: List<SavedThread>): List<SavedThread> = newestFirst.take(cap)

    protected fun thread(id: String, savedAt: Long, storageId: String? = buildThreadStorageId("b", id)) = SavedThread(
        threadId = id, boardId = "b", boardName = "board", title = "t$id", storageId = storageId, thumbnailPath = null,
        savedAt = savedAt, postCount = 1, imageCount = 0, videoCount = 0, totalSize = 10L, status = SaveStatus.COMPLETED,
    )

    /** Names an entry that is not valid can give, and a repeat of a valid save's folder. */
    protected val badNames = listOf(".", "..", " x", "a/b", "../keep", "x\\y")

    private enum class Where { NEWEST, OLDEST, MIDDLE }

    @Test fun readingPastTheCapDeletesOnlyTheFoldersOfValidSavesThatLostTheirPlace() {
        var cases = 0
        val problems = mutableListOf<String>()
        for (valid in listOf(cap - 1, cap, cap + 1, cap + 3)) {
            for (where in Where.entries) {
                problems += runCase(valid, where)
                cases++
            }
        }
        assertEquals(12, cases)
        assertEquals(emptyList<String>(), problems)
    }

    private fun runCase(validCount: Int, where: Where): List<String> = runBlocking {
        val problems = mutableListOf<String>()
        fun check(ok: Boolean, what: String) { if (!ok) problems += what }
        val files = InMemoryFileSystem()
        val good = (1..validCount).map { thread("v$it", savedAt = 1_000L + it * 10L) }
        val savedAtOfBad = when (where) {
            Where.NEWEST -> 9_000L
            Where.OLDEST -> 1L
            Where.MIDDLE -> 1_000L + (validCount / 2) * 10L + 5L
        }
        val bad = badNames.mapIndexed { i, name -> thread("bad$i", savedAt = savedAtOfBad + i, storageId = name) } +
            // The same folder as the oldest valid save, newer: one entry per folder stays (the newer).
            thread("v1-again", savedAt = savedAtOfBad + 50L, storageId = good.first().storageId)
        good.forEach { files.writeString("$AUTO_SAVE_DIRECTORY/${it.storageId}/metadata.json", "{}").getOrThrow() }
        // Folders an entry that is not valid points at, and one beside the save root.
        files.writeString("$AUTO_SAVE_DIRECTORY/a/b/metadata.json", "{}").getOrThrow()
        files.writeString("keep/metadata.json", "{}").getOrThrow()
        val left = leave(files, good + bad)

        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        repository.indexEntryLimit = cap
        val listed = repository.getAllThreads()

        // The valid saves, one per folder (the newer of the repeat and the save it repeats), newest first, up to the cap.
        val validOnePerFolder = left.filter { it in good || it == bad.last() }.groupBy { it.storageId }.values.map { same -> same.maxBy { it.savedAt } }
        val expected = keptByReading(validOnePerFolder.sortedByDescending { it.savedAt })
        val label = "$validCount valid, others $where"
        check(expected.map { it.threadId }.toSet() == listed.map { it.threadId }.toSet(), "$label: the list is ${listed.map { it.threadId }}")
        check(expected.size == listed.size, "$label: one entry each")
        val lost = validOnePerFolder.filter { it !in expected }.map { it.storageId!! }.toSet()
        withTimeoutOrNull(5_000L) { while (lost.any { files.exists("$AUTO_SAVE_DIRECTORY/$it") }) delay(10L) }
        delay(100L) // anything else the clean-up would do, it has done by now
        expected.forEach { check(files.exists("$AUTO_SAVE_DIRECTORY/${it.storageId}/metadata.json"), "$label: kept ${it.threadId}'s folder is gone") }
        check(indexIsThere(files), "$label: the index is gone")
        check(files.exists("$AUTO_SAVE_DIRECTORY/a/b/metadata.json"), "$label: a folder an entry that is not valid names is gone")
        check(files.exists("keep/metadata.json"), "$label: a folder beside the save root is gone")
        problems
    }
}

/** The sweep with the index in index.json. */
internal class SavedThreadIndexCapSweepTest : SavedThreadIndexCapSweepCases() {
    override suspend fun leave(files: FileSystem, threads: List<SavedThread>): List<SavedThread> {
        files.writeString(
            "$AUTO_SAVE_DIRECTORY/index.json",
            Json.encodeToString(SavedThreadIndex.serializer(), SavedThreadIndex(threads, 0L, 1L)),
        ).getOrThrow()
        return threads
    }

    override suspend fun indexIsThere(files: FileSystem) = files.exists("$AUTO_SAVE_DIRECTORY/index.json")

    /** The type a deletion from an index takes is made only from an entry that passed the index's check. */
    @Test fun aFolderIsMadeOnlyFromACheckedEntry() {
        badNames.forEach { name -> assertEquals(null, SavedThreadFolder.of(thread("x", 1L, storageId = name)), "'$name'") }
        assertEquals(null, SavedThreadFolder.of(thread("x", 1L, storageId = "")))
        assertEquals(buildThreadStorageId("b", "ok"), SavedThreadFolder.of(thread("ok", 1L))?.storageId)
        // No storage id written: the one built from the board and the thread, always plain.
        assertEquals(buildThreadStorageId("b", ".."), SavedThreadFolder.of(thread("..", 1L, storageId = null))?.storageId)
    }

    /** The repository's one delete refuses a path naming the save root or a place outside it, for every caller. */
    @Test fun theRepositorysDeleteRefusesARootOrOutsidePath() = runBlocking {
        val files = InMemoryFileSystem()
        files.writeString("$AUTO_SAVE_DIRECTORY/s/metadata.json", "{}").getOrThrow()
        files.writeString("keep/metadata.json", "{}").getOrThrow()
        val repository = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        listOf(".", "..", "", " ", "s/..", "../keep", "s//x", "./s").forEach { path ->
            assertEquals(true, repository.deletePath(path).isFailure, "'$path' is refused")
        }
        assertEquals(true, files.exists("$AUTO_SAVE_DIRECTORY/s/metadata.json"))
        assertEquals(true, files.exists("keep/metadata.json"))
        assertEquals(true, repository.deletePath("s").isSuccess)
        assertEquals(false, files.exists("$AUTO_SAVE_DIRECTORY/s/metadata.json"))
    }
}

/** The same sweep with the rows already in the auto-save index tables (one row a folder: the newer of a repeat). */
@RunWith(RobolectricTestRunner::class)
internal class SavedThreadIndexCapSweepRoomTest : SavedThreadIndexCapSweepCases() {
    private val tables = RoomSavedThreadIndexFixture("saved-thread-cap-sweep-room")

    @BeforeTest fun useTables() = tables.install()

    @AfterTest fun closeTables() = tables.close()

    override fun keptByReading(newestFirst: List<SavedThread>) = newestFirst

    override suspend fun leave(files: FileSystem, threads: List<SavedThread>): List<SavedThread> {
        tables.startOver()
        // The first use makes the tables, empty (there is no index.json to take in).
        assertEquals(emptyList(), SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY).getAllThreads())
        val rows = threads.groupBy { resolveSavedThreadStorageId(it) }.values.map { same -> same.maxBy { it.savedAt } }
        val made = checkNotNull(tables.tablesOf(AUTO_SAVE_DIRECTORY))
        withContext(historyDatabaseDispatcher) {
            made.inTransaction { made.dao.insertRows(rows.mapIndexed { i, row -> row.toSavedThreadRow(resolveSavedThreadStorageId(row), i.toLong()) }) }
        }
        tables.startProcess()
        return rows
    }

    override suspend fun indexIsThere(files: FileSystem) = withContext(historyDatabaseDispatcher) {
        checkNotNull(tables.tablesOf(AUTO_SAVE_DIRECTORY)).dao.rowCount() > 0
    }
}
