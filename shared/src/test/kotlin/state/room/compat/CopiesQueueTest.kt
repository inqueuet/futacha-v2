package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.room.history.FileHistorySourceMover
import com.valoser.futacha.shared.state.room.rowset.OwnPostSource
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadTables
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The copies of the user's data one at a time ([CompatDatabases.withCopies]): every user of the copies' queue waits
 * while "clear all history" holds it, writes nothing meanwhile, and goes on once the clear is done; and a waiting
 * user holds no thread (the ReentrantLock before held one per waiter, so a start's moves could fill the IO threads).
 *
 * The users, in a table: a new one is added here as a row (docs/work-queue-design-2026-12-14.md, `withCopiesLock`).
 */
@RunWith(RobolectricTestRunner::class)
class CopiesQueueTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private class World(val base: File) {
        val data = File(base, "data").apply { mkdirs() }
        val preRoom = File(base, "pre-room")
        val backups = File(base, "backups")
        /** What a user wrote where the clear deletes: nothing of it may appear while the clear holds the queue. */
        fun written(): List<File> = listOf(preRoom, backups).flatMap { it.walkTopDown().filter(File::isFile).toList() }
    }

    private class User(val name: String, val prepare: suspend World.() -> Unit = {}, val run: suspend World.() -> Unit)

    private val users = listOf(
        User("the daily backup", run = {
            val name = "copies-queue-${System.nanoTime()}.db"
            val store = AndroidCompatibilityStore(context, JvmFileSystem(base), name)
            try {
                store.initialize()
                checkNotNull(store.backUpUserDataIfDue(backups))
            } finally {
                store.closeForTest(); context.deleteDatabase(name)
            }
        }),
        User("the board list's move aside", run = {
            var raw: String? = """[{"id":"may","name":"虹裏","category":"","url":"https://may.2chan.net/b/","description":""}]"""
            AppBoardsSource({ raw }, { raw = it }, { raw = null }, data, preRoom, File(base, "nobackup/boards.moved")).moveAside("7")
        }),
        User("the own-post marks' move aside", run = {
            var value: String? = """{"t":["1"]}"""
            OwnPostSource({ value }, { value = it }, data, preRoom, File(base, "nobackup/own_post.moved")).moveAside("7")
        }),
        User("the history's move aside", prepare = {
            File(data, "files/private/history_store/manifest.json").apply { parentFile!!.mkdirs() }.writeText("[]")
        }, run = {
            FileHistorySourceMover(listOf(File(data, "files/private/history_store")), data, preRoom).moveAside("7")
        }),
        User("the auto-save index's move aside", prepare = {
            File(data, "files/autosaved_threads/index.json").apply { parentFile!!.mkdirs() }.writeText("{}")
        }, run = {
            val directory = File(data, "files/autosaved_threads")
            FileHistorySourceMover(
                SavedThreadIndexChoice.autoSaveIndexFiles(directory), data, preRoom, sourceName = SavedThreadTables.SOURCE,
                moreSources = { SavedThreadIndexChoice.autoSaveOperationBackups(directory) },
            ).moveAside("7")
        }),
    )

    private fun world(block: suspend kotlinx.coroutines.CoroutineScope.(World) -> Unit) = runBlocking {
        val base = Files.createTempDirectory("copies-queue").toFile()
        try { block(World(base)) } finally { base.deleteRecursively() }
    }

    /** Holds the copies' queue as "clear all history" does, until [release]. */
    private class Clear(val held: CompletableDeferred<Unit> = CompletableDeferred(), val release: CountDownLatch = CountDownLatch(1))

    private fun kotlinx.coroutines.CoroutineScope.hold(clear: Clear) = async(Dispatchers.IO) {
        CompatDatabases.withCopies { clear.held.complete(Unit); clear.release.await(10, TimeUnit.SECONDS) }
    }

    @Test fun everyUserWaitsWhileTheClearHoldsTheCopiesAndGoesOnAfter() {
        users.forEach { user ->
            world { w -> with(w) {
                user.prepare(w)
                val clear = Clear()
                val holder = hold(clear)
                withTimeout(10_000) { clear.held.await() }
                val waiting = async(Dispatchers.IO) { user.run(w) }
                assertNull(withTimeoutOrNull(300) { waiting.await() }, "${user.name}: waits for the clear")
                assertEquals(emptyList(), written(), "${user.name}: nothing written meanwhile")
                clear.release.countDown()
                withTimeout(10_000) { waiting.await() }
                holder.await()
                assertTrue(written().isNotEmpty(), "${user.name}: written once the clear is done")
            } }
        }
    }

    /** The sixth user, the pre-room clean-up at a start: on a started database, as the app runs it. */
    @Test fun theStartsCleanUpWaitsWhileTheClearHoldsTheCopies() = world { w -> with(w) {
        val name = CompatDatabases.DEFAULT_NAME
        context.deleteDatabase(name)
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            CompatDatabaseOpener(ctx, n, null, preRoom, File(base, "db-aside"), usableSpace = { _, _ -> Long.MAX_VALUE }, forceHelperForTest = force, onSetAside = onSetAside)
        }
        try {
            CompatDatabases.start(context, name)
            assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
            CompatDatabases.allowPreRoomCleanupAgainForTest()
            val clear = Clear()
            val holder = hold(clear)
            withTimeout(10_000) { clear.held.await() }
            val waiting = async(Dispatchers.IO) { CompatDatabases.cleanUpPreRoomIfDue(context) }
            assertNull(withTimeoutOrNull(300) { waiting.await() }, "the clean-up waits for the clear")
            clear.release.countDown()
            withTimeout(30_000) { waiting.await() }
            holder.await()
        } finally {
            CompatDatabases.openerForTest = null
            CompatDatabases.allowPreRoomCleanupAgainForTest()
            context.deleteDatabase(name)
        }
    } }

    @Test fun aUserWaitingForTheCopiesHoldsNoThread() {
        val one = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            users.drop(1).forEach { user ->
                world { w -> with(w) {
                    user.prepare(w)
                    val clear = Clear()
                    val holder = hold(clear)
                    withTimeout(10_000) { clear.held.await() }
                    val waiting = async(one) { user.run(w) }
                    val free = withTimeoutOrNull(2_000) { withContext(one) { "free" } }
                    clear.release.countDown()
                    withTimeout(10_000) { waiting.await() }
                    holder.await()
                    assertEquals("free", free, "${user.name}: its thread runs other work while it waits")
                } }
            }
        } finally {
            one.close()
        }
    }

    /**
     * A caller cancelled while its copy runs is held until the copy ended: the daily backup holds the store's Mutex and
     * uses its connection inside the copy, so a caller let go at once would let the store close (its lease released)
     * under the copy. Held at the copy's attach, the caller cancelled: the store's close waits; let go, the backup ends
     * whole and then the close goes on.
     */
    @Test fun aCancelledBackupKeepsTheStoreOpenUntilItsCopyEnded() = world { w -> with(w) {
        val name = "copies-queue-cancel-${System.nanoTime()}.db"
        val store = AndroidCompatibilityStore(context, JvmFileSystem(base), name)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            store.initialize()
            CompatDatabases.backupCheckpointForTest = { point ->
                if (point == CompatUserDataBackup.Point.ATTACHED) {
                    reached.countDown()
                    check(release.await(10, TimeUnit.SECONDS)) { "never let go" }
                }
            }
            val backup = async(Dispatchers.IO) { store.backUpUserDataIfDue(backups) }
            assertTrue(reached.await(10, TimeUnit.SECONDS), "the copy reached its attach")
            backup.cancel()
            val closing = async(Dispatchers.IO) { store.closeForTest() }
            assertNull(withTimeoutOrNull(300) { closing.await() }, "the store stays open while the copy runs")
            release.countDown()
            withTimeout(10_000) { closing.await() }
            // The rows are copied: the store may close, and the copy is checked and named with nothing held.
            withTimeout(10_000) { backup.join() }
            assertTrue(backup.isCancelled, "the cancel went on to the caller")
            assertTrue(written().any { it.name.endsWith(".db") }, "the backup ended whole: ${written()}")
        } finally {
            release.countDown()
            CompatDatabases.backupCheckpointForTest = {}
            store.closeForTest(); context.deleteDatabase(name)
        }
    } }
}
