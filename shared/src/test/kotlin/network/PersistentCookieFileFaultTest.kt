package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.cookie.Cookie
import com.valoser.futacha.shared.network.url.Url
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.FileReadSource
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The cookie file's two copies, a read that fails and a file of a newer version, as the person sees the cookies after. */
class PersistentCookieFileFaultTest {
    private val path = "private/cookies/cookies.json"
    private val url = Url("https://may.2chan.net/b/")

    /** Every test ends within a bound: a defect that leaves a gate or a hook waiting fails the test, never hangs it. */
    private fun timed(block: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(30_000) { block() } }

    private suspend fun names(fs: FileSystem) = PersistentCookieStorage(fs, path).listCookies().map { it.name }.toSet()

    /** A cookie deleted (all at once, or that one) never comes back when the primary copy is damaged after. */
    @Test fun aDeletedCookieNeverComesBackFromTheBackup() = timed {
        for (deletion in listOf("all", "one")) for (damage in listOf("", "{broken")) {
            val fs = FaultyFileSystem()
            PersistentCookieStorage(fs, path).apply {
                addCookie(url, Cookie("pwdc", "secret", path = "/"))
                addCookie(url, Cookie("kept", "1", path = "/"))
                if (deletion == "all") clearAll() else removeCookie("may.2chan.net", "/", "pwdc")
            }
            val after = if (deletion == "all") emptySet() else setOf("kept")
            assertEquals(after, names(fs), deletion)
            fs.writeString(path, damage).getOrThrow()
            assertEquals(after, names(fs), "$deletion, primary damaged to '$damage'")
        }
    }

    /** A first read that fails is not read as no cookies: nothing is written over the file, and nothing is lost. */
    @Test fun aFailedFirstReadKeepsTheFileAndLaysTheChangesOverIt() = timed {
        val fs = FaultyFileSystem()
        PersistentCookieStorage(fs, path).apply {
            addCookie(url, Cookie("old", "1", path = "/"))
            addCookie(url, Cookie("gone", "1", path = "/"))
        }
        val before = fs.readString(path).getOrThrow()
        var failReads = true
        val flaky = object : FileSystem by fs {
            override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
                if (failReads) Result.failure(IOException("storage busy")) else fs.readByteStream(path, block)
        }
        val storage = PersistentCookieStorage(flaky, path)
        storage.addCookie(url, Cookie("new", "1", path = "/"))
        assertTrue(runCatching { storage.removeCookie("may.2chan.net", "/", "gone") }.isFailure, "the deletion is not told as done")
        assertEquals(before, fs.readString(path).getOrThrow(), "nothing written over the unread file")
        failReads = false
        assertEquals(setOf("old", "new"), storage.listCookies().map { it.name }.toSet())
        assertEquals(setOf("old", "new"), names(fs), "written once read")
    }

    private class SlowReads(private val fs: FileSystem) : FileSystem by fs {
        val gate = CompletableDeferred<Unit>()
        val reads = AtomicInteger()
        var whileReading: () -> Unit = {}
        override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> {
            reads.incrementAndGet()
            whileReading()
            gate.await()
            return fs.readByteStream(path, block)
        }
    }

    private fun PersistentCookieStorage.lockHeld(): Boolean =
        (PersistentCookieStorage::class.java.getDeclaredField("mutex").apply { isAccessible = true }.get(this) as Mutex).isLocked

    private suspend fun waitFor(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(5) }

    /** The first read of the file runs outside the jar's lock, once for every caller waiting on it. */
    @Test fun theFirstReadIsSharedAndRunsOutsideTheLock() = timed {
        val fs = FaultyFileSystem()
        PersistentCookieStorage(fs, path).addCookie(url, Cookie("old", "1", path = "/"))
        val slow = SlowReads(fs)
        val storage = PersistentCookieStorage(slow, path)
        var lockedWhileReading: Boolean? = null
        slow.whileReading = { lockedWhileReading = storage.lockHeld() }
        val callers = List(3) { async(Dispatchers.Default) { storage.listCookies().map { it.name } } }
        waitFor { slow.reads.get() == 1 }
        delay(100)
        assertEquals(1, slow.reads.get(), "one read for every caller")
        assertEquals(false, lockedWhileReading, "no file work under the lock")
        slow.gate.complete(Unit)
        callers.forEach { assertEquals(listOf("old"), it.await()) }
        assertEquals(1, slow.reads.get())
    }

    /** A cancelled first reader ends its own call only: the callers waiting on its read read again. */
    @Test fun aCancelledFirstReaderLeavesTheOthersTheirOwnRead() = timed {
        val fs = FaultyFileSystem()
        PersistentCookieStorage(fs, path).addCookie(url, Cookie("old", "1", path = "/"))
        val slow = SlowReads(fs)
        val storage = PersistentCookieStorage(slow, path)
        val first = launch(Dispatchers.Default) { storage.listCookies() }
        waitFor { slow.reads.get() == 1 }
        val second = async(Dispatchers.Default) { storage.listCookies().map { it.name } }
        delay(50)
        first.cancelAndJoin()
        waitFor { slow.reads.get() == 2 }
        slow.gate.complete(Unit)
        assertEquals(listOf("old"), second.await())
    }

    /**
     * A change made after a failed read is not written while another caller has read the file but not yet taken its
     * cookies in: the jar then lacks them (the file's read alone lets a write through).
     */
    @Test fun aChangeAfterAFailedReadIsNotWrittenBeforeTheFileIsTakenIn() = timed {
        val fs = FaultyFileSystem()
        PersistentCookieStorage(fs, path).addCookie(url, Cookie("old", "1", path = "/"))
        val before = fs.readString(path).getOrThrow()
        var failReads = true
        val flaky = object : FileSystem by fs {
            override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
                if (failReads) Result.failure(IOException("storage busy")) else fs.readByteStream(path, block)
        }
        val storage = PersistentCookieStorage(flaky, path)
        val failedReadIn = CompletableDeferred<Unit>()
        val goodReadIn = CompletableDeferred<Unit>()
        val changeDone = CompletableDeferred<Unit>()
        storage.afterReadForTest = { read ->
            if (!read) { failedReadIn.complete(Unit); goodReadIn.await() } else { goodReadIn.complete(Unit); changeDone.await() }
        }
        val change = async(Dispatchers.Default) { runCatching { storage.addCookie(url, Cookie("new", "1", path = "/")) } }
        failedReadIn.await()
        failReads = false
        val reader = async(Dispatchers.Default) { storage.listCookies().map { it.name }.toSet() }
        change.await()
        assertEquals(before, fs.readString(path).getOrThrow(), "nothing written before the file's cookies were in the jar")
        changeDone.complete(Unit)
        assertEquals(setOf("old", "new"), reader.await())
    }

    /** A file of a newer version is kept aside, never written over with this version's form. */
    @Test fun aNewerVersionsFileIsKeptAside() = timed {
        val fs = FaultyFileSystem()
        val newer = """{"version":9,"revision":3,"cookies":[],"more":"kept"}"""
        fs.writeString(path, newer).getOrThrow()
        PersistentCookieStorage(fs, path).addCookie(url, Cookie("new", "1", path = "/"))
        assertEquals(newer, fs.readString("$path.unreadable").getOrThrow())
        assertEquals(setOf("new"), names(fs))
    }
}
