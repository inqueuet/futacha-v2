package com.valoser.futacha.shared.state.room.savedthread

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.repository.SavedThreadIndexRouting
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.AndroidFileSystem
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S2 (design part 2, 4-6 "索引の追加・削除が上限の近くで今より遅くない"): adds and deletes on an auto-save index at its
 * 20,000-entry cap, on index.json and on the tables, both on the disk (AndroidFileSystem under Robolectric, the JVM).
 * Prints the times for the commit; checks that both end with the same index. The times are not asserted (a loaded
 * machine would make the suite flaky); the commit records them.
 */
@RunWith(RobolectricTestRunner::class)
class SavedThreadIndexNearLimitMeasurementTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val files = AndroidFileSystem(context)
    private val directory = File(files.resolveAbsolutePath(AUTO_SAVE_DIRECTORY))
    private val room = RoomSavedThreadIndexFixture("saved-thread-near-limit")

    @AfterTest fun close() {
        SavedThreadIndexRouting.overrideForTest = null
        room.close()
        directory.deleteRecursively()
    }

    private fun thread(no: Int, savedAt: Long) = SavedThread(
        threadId = no.toString(), boardId = "b", boardName = "虹裏", title = "スレッドの題 $no", storageId = "b__$no",
        thumbnailPath = "b__$no/thumb.jpg", savedAt = savedAt, postCount = 100, imageCount = 20, videoCount = 1,
        totalSize = 1_000L, status = SaveStatus.COMPLETED, mediaSize = 900L,
    )

    private fun seed() {
        directory.deleteRecursively()
        directory.mkdirs()
        val threads = (1..CAP).map { thread(it, savedAt = 1_000_000L - it) }
        File(directory, "index.json").writeText(
            Json.encodeToString(SavedThreadIndex.serializer(), SavedThreadIndex(threads, threads.sumOf { it.totalSize }, 1L))
        )
    }

    /** Median and total of each kind of operation, in ms. */
    private data class Times(val addMedian: Double, val addTotal: Double, val deleteMedian: Double, val deleteTotal: Double)

    private suspend fun measure(repository: SavedThreadRepository): Pair<Times, SavedThreadIndex> {
        repository.loadIndex()
        val adds = (1..OPERATIONS + WARM_UP).map { step ->
            val started = System.nanoTime()
            repository.addThreadToIndex(thread(100_000 + step, savedAt = 2_000_000L + step), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            (System.nanoTime() - started) / 1e6
        }.drop(WARM_UP)
        val deletes = (1..OPERATIONS + WARM_UP).map { step ->
            val started = System.nanoTime()
            repository.removeThreadFromIndex((step * 7).toString(), "b").getOrThrow()
            (System.nanoTime() - started) / 1e6
        }.drop(WARM_UP)
        val times = Times(adds.sorted()[adds.size / 2], adds.sum(), deletes.sorted()[deletes.size / 2], deletes.sum())
        return times to repository.loadIndex()
    }

    @Test fun addsAndDeletesAtTheCapOnIndexJsonAndOnTheTables() = runBlocking {
        seed()
        SavedThreadIndexRouting.overrideForTest = { _, _, _ -> null }
        val (onFile, fileIndex) = measure(SavedThreadRepository(files, AUTO_SAVE_DIRECTORY))
        seed()
        room.install()
        val (onTables, tableIndex) = measure(SavedThreadRepository(files, AUTO_SAVE_DIRECTORY))
        println("12-S2 near the cap ($CAP entries, JVM/Robolectric, disk): index.json $onFile")
        println("12-S2 near the cap ($CAP entries, JVM/Robolectric, disk): tables     $onTables")
        assertEquals(CAP - OPERATIONS - WARM_UP, fileIndex.threads.size)
        assertEquals(fileIndex.threads, tableIndex.threads)
        assertEquals(fileIndex.totalSize, tableIndex.totalSize)
    }

    private companion object {
        const val CAP = 20_000
        const val OPERATIONS = 20
        const val WARM_UP = 3
    }
}
