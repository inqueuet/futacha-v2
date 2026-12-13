package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlin.test.*

class AppStateHistoryManifestFailureTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val main = "private/history_store/manifest.json"
    private val backup = "$main.backup"
    private val original = listOf(entry("111"), entry("222"))

    private class Files(val delegate: InMemoryFileSystem = InMemoryFileSystem()) : FileSystem by delegate {
        var unreadable = emptySet<String>()
        var failWrites = false
        val readFailed = CompletableDeferred<Unit>()
        override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> {
            if (path !in unreadable) return delegate.readByteStream(path, block)
            readFailed.complete(Unit)
            return Result.failure(IllegalStateException("temporarily unavailable"))
        }
        override suspend fun writeString(path: String, content: String): Result<Unit> =
            if (failWrites) Result.failure(IllegalStateException("read-only storage")) else delegate.writeString(path, content)
    }

    private fun entry(id: String) = ThreadHistoryEntry(id, "b", "title-$id", "", "board",
        "https://may.2chan.net/b/", lastVisitedEpochMillis = 100, replyCount = 1)

    private suspend fun files() = Files().also {
        AppStateHistoryFileStore(it, json, "seed").persistHistorySnapshot(original)
    }

    @Test fun anActionGetsAReadFailureInsteadOfWaitingForAnUnavailableHistoryFlow(): Unit = runBlocking {
        val files = files().apply { unreadable = setOf(main, backup) }
        val store = AppStateStore(FakePlatformStateStorage(), AppStateHistoryFileStore(files, json, "action"), json)
        try {
            withTimeout(5_000) { assertFailsWith<AppStateHistoryUnavailableException> { store.readHistory() } }
            files.unreadable = emptySet()
            assertEquals(original, store.readHistory())
        } finally { store.close() }
    }
    @Test fun anEntryWhoseDeletionFailedDoesNotReturnWhenTheManifestIsRebuilt(): Unit = runBlocking {
        val backing = InMemoryFileSystem()
        val files = object : FileSystem by backing {
            override suspend fun delete(path: String): Result<Unit> =
                if (path.startsWith("private/history_store/entries/")) Result.failure(IllegalStateException("cannot unlink"))
                else backing.delete(path)
        }
        val store = AppStateHistoryFileStore(files, json, "delete")
        store.persistHistorySnapshot(original)
        store.persistHistorySnapshot(original.take(1))
        backing.writeString(main, "corrupt").getOrThrow()
        backing.writeString(backup, "corrupt").getOrThrow()
        assertEquals(original.take(1), AppStateHistoryFileStore(files, json, "rebuild").readHistorySnapshot { "[]" })
    }
    @Test fun clearingWithFailedUnlinksRebuildsAnEmptyHistoryRatherThanWaiting(): Unit = runBlocking {
        val backing = InMemoryFileSystem()
        val files = object : FileSystem by backing {
            override suspend fun deleteRecursively(path: String): Result<Unit> = Result.failure(IllegalStateException("cannot remove directory"))
            override suspend fun delete(path: String): Result<Unit> =
                if (path.startsWith("private/history_store/entries/")) Result.failure(IllegalStateException("cannot unlink"))
                else backing.delete(path)
        }
        val store = AppStateHistoryFileStore(files, json, "delete")
        store.persistHistorySnapshot(original)
        store.persistHistorySnapshot(emptyList())
        backing.writeString(main, "corrupt").getOrThrow()
        backing.writeString(backup, "corrupt").getOrThrow()
        assertEquals(emptyList(), AppStateHistoryFileStore(files, json, "rebuild").readHistorySnapshot { "[]" })
    }
    @Test fun existingUnreadableManifestsAreNotAnEmptyLegacyHistory(): Unit = runBlocking {
        val files = files().apply { unreadable = setOf(main, backup) }
        val reader = AppStateHistoryFileStore(files, json, "read")
        assertFailsWith<IllegalStateException> { reader.readHistorySnapshot { "[]" } }
    }

    @Test fun aFailedReadCanBeRetriedWithoutRecreatingTheStore(): Unit = runBlocking {
        val files = files().apply { unreadable = setOf(main, backup) }
        val reader = AppStateHistoryFileStore(files, json, "read")
        runCatching { reader.readHistorySnapshot { "[]" } }
        files.unreadable = emptySet()
        assertEquals(original, reader.readHistorySnapshot { "[]" })
    }

    @Test fun unreadableManifestsCannotBeReplacedByALaterWrite(): Unit = runBlocking {
        val files = files()
        val before = files.delegate.readString(main).getOrThrow()
        files.unreadable = setOf(main, backup)
        val writer = AppStateHistoryFileStore(files, json, "write")
        assertFailsWith<IllegalStateException> { writer.persistHistorySnapshot(listOf(entry("333"))) }
        assertEquals(before, files.delegate.readString(main).getOrThrow())
        assertEquals(before, files.delegate.readString(backup).getOrThrow())
        files.unreadable = emptySet()
        assertEquals(original, writer.readHistorySnapshot { "[]" })
    }

    /**
     * Broken manifests, and the entry files' folder cannot be listed just now: the history is not made again from
     * nothing over the entries there, and it comes back once the folder lists. A failed listing read as an empty folder
     * wrote an empty history over them.
     */
    @Test fun aFolderThatCannotBeListedDoesNotRebuildAnEmptyHistory(): Unit = runBlocking {
        val backing = InMemoryFileSystem()
        var listable = false
        val files = object : FileSystem by backing {
            override suspend fun listFiles(directory: String): List<String> =
                if (!listable && directory.startsWith("private/history_store/entries")) throw java.io.IOException("cannot list")
                else backing.listFiles(directory)
        }
        AppStateHistoryFileStore(files, json, "seed").persistHistorySnapshot(original)
        backing.writeString(main, "corrupt").getOrThrow()
        backing.writeString(backup, "corrupt").getOrThrow()
        val read = runCatching { AppStateHistoryFileStore(files, json, "rebuild").readHistorySnapshot { "[]" } }
        assertNotEquals(emptyList(), read.getOrNull(), "the history was not made from nothing")
        listable = true
        assertEquals(original.toSet(), AppStateHistoryFileStore(files, json, "later").readHistorySnapshot { "[]" }.toSet())
    }

    /** L134: broken manifests are made again from the entry files, not from a stale legacy copy. */
    @Test fun corruptExistingManifestsDoNotImportAStaleLegacyCopy(): Unit = runBlocking {
        val files = files()
        files.delegate.writeString(main, "corrupt").getOrThrow()
        files.delegate.writeString(backup, "corrupt").getOrThrow()
        val reader = AppStateHistoryFileStore(files, json, "corrupt")
        assertEquals(original.toSet(), reader.readHistorySnapshot { encodeAppStateHistory(listOf(entry("obsolete")), json) }.toSet())
        assertNotEquals("corrupt", files.delegate.readString(main).getOrThrow())
        assertNotEquals("corrupt", files.delegate.readString(backup).getOrThrow())
    }

    /** L134: the rebuilt manifest lists the newest visit first, and a later start reads it as usual. */
    @Test fun brokenManifestsAreRebuiltNewestVisitFirst(): Unit = runBlocking {
        val files = Files()
        val visits = listOf(entry("1").copy(lastVisitedEpochMillis = 100), entry("2").copy(lastVisitedEpochMillis = 300),
            entry("3").copy(lastVisitedEpochMillis = 200))
        AppStateHistoryFileStore(files, json, "seed").persistHistorySnapshot(visits)
        files.delegate.writeString(main, "{").getOrThrow()
        files.delegate.writeString(backup, "{").getOrThrow()
        val expected = listOf("2", "3", "1")
        assertEquals(expected, AppStateHistoryFileStore(files, json, "rebuild").readHistorySnapshot { "[]" }.map { it.threadId })
        assertEquals(expected, AppStateHistoryFileStore(files, json, "restart").readHistorySnapshot { "[]" }.map { it.threadId })
    }

    /** L134: the observable history comes (a mode switch waiting on it goes on), and it can be cleared again. */
    @Test fun brokenManifestsDoNotKeepTheObservedHistoryWaiting(): Unit = runBlocking {
        val files = files()
        files.delegate.writeString(main, "corrupt").getOrThrow()
        files.delegate.writeString(backup, "corrupt").getOrThrow()
        val store = AppStateStore(FakePlatformStateStorage(), AppStateHistoryFileStore(files, json, "observe"), json)
        try {
            assertEquals(original.toSet(), withTimeout(5_000) { store.history.first() }.toSet())
            store.setHistory(emptyList())
            assertEquals(emptyList(), AppStateHistoryFileStore(files, json, "after-clear").readHistorySnapshot { "[]" })
        } finally { store.close() }
    }

    /**
     * Broken manifests, and one entry file that cannot be read just now: the history opens with what reads, and the
     * entry that did not read is still named in the manifest made again, so it is back once it reads (it used to be
     * left out of that manifest, and so lost for good). A history added meanwhile does not drop it either.
     */
    @Test fun anEntryThatCouldNotBeReadDuringTheRebuildComesBackLater(): Unit = runBlocking {
        val files = files()
        files.delegate.writeString(main, "corrupt").getOrThrow()
        files.delegate.writeString(backup, "corrupt").getOrThrow()
        val names = files.delegate.listFiles("private/history_store/entries")
        assertEquals(2, names.size)
        files.unreadable = setOf("private/history_store/entries/${names.first()}")
        val store = AppStateHistoryFileStore(files, json, "partial")
        val first = store.readHistorySnapshot { "[]" }
        assertEquals(1, first.size)
        store.persistHistorySnapshot(first + entry("333"))
        files.unreadable = emptySet()
        assertEquals(setOf("111", "222", "333"),
            AppStateHistoryFileStore(files, json, "restart").readHistorySnapshot { "[]" }.map { it.threadId }.toSet())
    }

    /** Entry files that cannot be read now may be readable later: nothing is replaced, the read still waits. */
    @Test fun brokenManifestsWithUnreadableEntriesStillWait(): Unit = runBlocking {
        val files = files()
        files.delegate.writeString(main, "corrupt").getOrThrow()
        files.delegate.writeString(backup, "corrupt").getOrThrow()
        files.unreadable = files.delegate.listFiles("private/history_store/entries").map { "private/history_store/entries/$it" }.toSet()
        assertFailsWith<IllegalStateException> { AppStateHistoryFileStore(files, json, "wait").readHistorySnapshot { "[]" } }
        assertEquals("corrupt", files.delegate.readString(main).getOrThrow())
    }

    @Test fun theObservableStoreDoesNotPublishOrPersistAFabricatedEmptyHistory(): Unit = runBlocking {
        val files = files().apply { unreadable = setOf(main, backup) }
        val storage = FakePlatformStateStorage().apply { updateHistoryJson("[]") }
        val store = AppStateStore(storage, AppStateHistoryFileStore(files, json, "observe"), json)
        val observation = async { store.history.first() }
        try {
            withTimeout(5_000) { files.readFailed.await() }
            assertNull(withTimeoutOrNull(200) { observation.await() }, "An unavailable read must not publish an empty snapshot")
            store.prependOrReplaceHistoryEntry(entry("333"))
            files.unreadable = emptySet()
            // A subsequent storage event must retry the read in the same subscription.
            storage.updateHistoryJson(" [] ")
            assertEquals(original, withTimeout(5_000) { observation.await() })
            assertEquals(original, AppStateHistoryFileStore(files, json, "restart").readHistorySnapshot { "[]" })
        } finally { observation.cancel(); store.close() }
    }

    @Test fun aLegacyBackupUpgradeFailureStillAllowsReadingTheHistory(): Unit = runBlocking {
        val files = files()
        val legacy = files.delegate.readString(main).getOrThrow().replace(Regex("\"version\":\\d+,"), "")
        files.delegate.writeString(main, legacy).getOrThrow()
        files.delegate.writeString(backup, legacy).getOrThrow()
        files.failWrites = true
        val reader = AppStateHistoryFileStore(files, json, "read-only")
        assertEquals(original, reader.readHistorySnapshot { "[]" })
        assertEquals(legacy, files.delegate.readString(main).getOrThrow())
        assertEquals(legacy, files.delegate.readString(backup).getOrThrow())
    }
}
