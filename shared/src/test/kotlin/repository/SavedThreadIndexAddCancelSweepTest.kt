package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.state.room.savedthread.WatchedCalls
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.runUntilDeath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.InvocationTargetException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Adding a save to the index has one commit point, its row. The caller is cancelled before and during every call the
 * add makes of the file system and of the index's store, with an earlier save of the thread in place: an add that ends
 * as cancelled wrote no row, so the caller may remove the folder; an add whose row is written says so. Either way the
 * folder the index names is there. The same with a call failing, and with the process killed at each call.
 */
internal abstract class SavedThreadIndexAddCancelSweepCases {
    protected abstract val index: SweptSavedThreadIndex

    private fun save(at: Long) = SavedThread(
        threadId = "1", boardId = "b", boardName = "board", title = "t", storageId = "s$at", thumbnailPath = null, savedAt = at,
        postCount = 1, imageCount = 0, videoCount = 0, totalSize = 10L, status = SaveStatus.COMPLETED
    )
    private val old = save(100L)
    private val new = save(200L)

    /** The earlier save in the index and its folder, and the new save's folder, not indexed yet. */
    private suspend fun seed(files: FileSystem) {
        val plain = SavedThreadRepository(files, baseDirectory = AUTO_SAVE_DIRECTORY)
        files.writeString("$AUTO_SAVE_DIRECTORY/${old.storageId}/metadata.json", "{}").getOrThrow()
        plain.addThreadToIndex(old, startedAtMillis = Long.MAX_VALUE).getOrThrow()
        files.writeString("$AUTO_SAVE_DIRECTORY/${new.storageId}/metadata.json", "{}").getOrThrow()
    }

    /** The calls of one add, of the files and of the index's store, by name; [adding] is cancelled at number [at] (from 0). */
    private class CancellingCalls(val at: Int, val before: Boolean) : WatchedCalls {
        @Volatile var adding: Job? = null
        val made = ArrayList<String>()

        override fun <T> call(name: String, make: () -> T): T {
            val job = adding ?: return make()
            val now = synchronized(made) { made += name; made.size - 1 == at }
            if (now && before) job.cancel()
            return make().also { if (now && !before) job.cancel() }
        }

        /** [files] with every call of them told here. */
        fun watching(files: FileSystem): FileSystem =
            java.lang.reflect.Proxy.newProxyInstance(FileSystem::class.java.classLoader, arrayOf(FileSystem::class.java)) { _, method, args ->
                call(method.name + if ("/index.json" in args?.firstOrNull().toString()) " /index.json" else "") {
                    try {
                        method.invoke(files, *args.orEmpty())
                    } catch (thrown: InvocationTargetException) {
                        throw thrown.targetException
                    }
                }
            } as FileSystem
    }

    /** The clean-ups an add leaves running are over: the calls of the next run are its own. */
    private suspend fun awaitCleanups() = cleanups.awaitAll()

    private val cleanups = WatchedSavedThreadCleanups()

    @AfterTest fun endCleanups() = cleanups.close()

    /** One add cancelled at its call number [at]: before it, or once it happened. Returns the calls made. */
    private fun addCancelledAt(at: Int, before: Boolean): List<String> = runBlocking {
        val calls = CancellingCalls(at, before)
        index.startRun(calls)
        val disk = InMemoryFileSystem()
        seed(disk)
        awaitCleanups()
        val repository = SavedThreadRepository(calls.watching(disk), baseDirectory = AUTO_SAVE_DIRECTORY)
        val outcome = supervisorScope {
            // What the add answered, also when its caller was cancelled as it ended.
            var answered = false
            val watched = async(start = CoroutineStart.LAZY) { repository.addThreadToIndex(new, startedAtMillis = Long.MAX_VALUE).also { answered = it.isSuccess } }
            calls.adding = watched
            try { watched.await() } catch (_: CancellationException) { /* Told by [answered]. */ }
            answered
        }
        awaitCleanups()
        calls.adding = null
        val plain = SavedThreadRepository(disk, baseDirectory = AUTO_SAVE_DIRECTORY)
        val named = plain.getAllThreads().single()
        val step = "call $at (${calls.made.getOrNull(at)}), ${if (before) "before" else "during"}"
        assertEquals(outcome, named.storageId == new.storageId, "$step: the add said $outcome and the index names ${named.storageId}")
        assertEquals(named.storageId == new.storageId, plain.namesStorage(checkNotNull(new.storageId)), step)
        assertTrue(disk.exists("$AUTO_SAVE_DIRECTORY/${named.storageId}/metadata.json"), "$step: the index names a folder that is gone")
        calls.made.toList()
    }

    @Test fun anAddCancelledAtAnyStepNamesAFolderThatIsThere() {
        val calls = addCancelledAt(Int.MAX_VALUE, before = true)
        assertTrue(calls.size > 2, "the add made these calls only: $calls")
        index.checkReached(calls)
        for (before in listOf(true, false)) for (at in calls.indices) addCancelledAt(at, before)
    }

    /** One add with [fault] set on its disk: the disk, and what the add said (null: the process died). */
    private suspend fun addUnder(fault: (FaultyFileSystem) -> Unit): Pair<FaultyFileSystem, Boolean?> {
        val fs = FaultyFileSystem()
        index.startRun(stepsOf(fs))
        seed(fs)
        awaitCleanups()
        fs.resetCounting()
        fault(fs)
        index.startProcess()
        val repository = SavedThreadRepository(object : FileSystem by fs {}, baseDirectory = AUTO_SAVE_DIRECTORY)
        var said: Boolean? = null
        runUntilDeath { said = repository.addThreadToIndex(new, startedAtMillis = Long.MAX_VALUE).isSuccess }
        awaitCleanups()
        return fs to said.takeUnless { fs.dead }
    }

    /** The one row of the next start's index, whose folder must be there. */
    private suspend fun namedByTheNextStart(fs: FaultyFileSystem, how: String): String? {
        val log = fs.log.toList()
        fs.restart()
        index.startProcess()
        val named = SavedThreadRepository(object : FileSystem by fs {}, baseDirectory = AUTO_SAVE_DIRECTORY).getAllThreads()
        assertEquals(1, named.size, "$how: one row of the thread; steps: $log")
        assertTrue(fs.exists("$AUTO_SAVE_DIRECTORY/${named.single().storageId}/metadata.json"),
            "$how: the index names ${named.single().storageId}, whose folder is gone; steps: $log")
        return named.single().storageId
    }

    @Test fun anAddKilledAtAnyStepLeavesARowWhoseFolderIsThere() = runBlocking {
        val good = addUnder {}.first
        index.checkReached(good.log.toList())
        val steps = good.steps
        val named = (1..steps).map { dieAt ->
            val (fs, _) = addUnder { it.dieAt = dieAt }
            assertTrue(fs.dead, "step $dieAt was a kill")
            namedByTheNextStart(fs, "killed at step $dieAt")
        }
        assertEquals(setOf(old.storageId, new.storageId), named.toSet(), "some kill came before the commit and some after it")
    }

    @Test fun anAddWithAnyStepFailingSaysWhatTheIndexNames() = runBlocking {
        val steps = addUnder {}.first.steps
        for (failAt in 1..steps) {
            val (fs, said) = addUnder { it.failAt = failAt }
            assertTrue(fs.failedOwnStep, "step $failAt was failed")
            val how = "failed at step $failAt (${fs.failed})"
            assertEquals(said, namedByTheNextStart(fs, how) == new.storageId, "$how: the add said $said")
        }
    }
}

/** The sweep with the index in index.json. */
internal class SavedThreadIndexAddCancelSweepTest : SavedThreadIndexAddCancelSweepCases() {
    override val index = SweptIndexJson()
}

/** The same sweep on the auto-save index tables, the calls of their transaction among the steps. */
@RunWith(RobolectricTestRunner::class)
internal class SavedThreadIndexAddCancelSweepRoomTest : SavedThreadIndexAddCancelSweepCases() {
    override val index = SweptIndexTables("saved-thread-add-sweep-room")

    @AfterTest fun closeTables() = index.close()
}
