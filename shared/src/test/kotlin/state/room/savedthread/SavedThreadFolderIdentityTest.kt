package com.valoser.futacha.shared.state.room.savedthread

import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.state.room.history.HistoryTestDatabase.Companion.offMain
import com.valoser.futacha.shared.util.FileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S2 (design part 2, 0-2 5 and 4-5): the orphan scan keeps what it learnt in saved_thread_folder_identity - a new
 * process reads only the metadata.json files that changed since, folders that went leave the table, and an orphan
 * folder of a deleted thread is still found and removed as before.
 */
@RunWith(RobolectricTestRunner::class)
class SavedThreadFolderIdentityTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val room = RoomSavedThreadIndexFixture("saved-thread-folder-identity-test").also { it.install() }
    private val base = "saved_threads"

    @AfterTest fun close() = room.close()

    /** Counts metadata.json reads; a file's "time" is its contents' hash (it changes when the file is written anew). */
    private class TimedFileSystem(val delegate: InMemoryFileSystem = InMemoryFileSystem()) : FileSystem by delegate {
        var metadataReads = 0
        override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> {
            if (path.endsWith("metadata.json")) metadataReads += 1
            return delegate.readByteStream(path, block)
        }
        override suspend fun lastModifiedMillis(path: String): Long? =
            delegate.readBytes(path).getOrNull()?.contentHashCode()?.toLong()
    }

    private fun metadata(threadId: String, title: String = "題") = SavedThreadMetadata(
        threadId = threadId, boardId = "b", boardName = "虹裏", boardUrl = "https://may.2chan.net/b/futaba.php", title = title,
        storageId = buildThreadStorageId("b", threadId), savedAt = 100L, expiresAtLabel = null, posts = emptyList(), totalSize = 10L,
    )

    private suspend fun TimedFileSystem.folder(name: String, metadata: SavedThreadMetadata) =
        delegate.writeString("$base/$name/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), metadata)).getOrThrow()

    /** A repository of a new process, on the tables. */
    private suspend fun process(files: TimedFileSystem) = SavedThreadRepository(files, base).also { it.loadIndex() }

    private fun keptFolders() = offMain { checkNotNull(room.tablesOf(base)).dao.folderIdentities().associate { it.storageId to it.purgeIdentity } }

    @Test fun aNewProcessReadsOnlyTheMetadataThatChanged() = runBlocking {
        val files = TimedFileSystem()
        (1..4).forEach { files.folder(buildThreadStorageId("b", "$it"), metadata("$it")) }
        process(files).purgeThreadStorage("1", "b").getOrThrow()
        assertTrue(files.metadataReads >= 4)
        assertEquals((1..4).associate { buildThreadStorageId("b", "$it") to "b|$it" }.keys, keptFolders().keys)

        val before = files.metadataReads
        process(files).purgeThreadStorage("2", "b").getOrThrow()
        // The folder about to be deleted is looked at once more under its lock (a later save, another thread's); no other is.
        assertEquals(before + 1, files.metadataReads, "nothing changed: only the metadata.json of the folder that goes is read")
        assertTrue(!files.delegate.exists("$base/${buildThreadStorageId("b", "2")}"))

        files.folder(buildThreadStorageId("b", "4"), metadata("4", title = "書き直した"))
        process(files).purgeThreadStorage("3", "b").getOrThrow()
        assertEquals(before + 3, files.metadataReads, "only the metadata.json written since, and the one of the folder that goes, are read")
        assertEquals(setOf(buildThreadStorageId("b", "3"), buildThreadStorageId("b", "4")), keptFolders().keys, "the folders that went left the table")
        assertTrue(files.delegate.exists("$base/${buildThreadStorageId("b", "4")}"))
    }

    @Test fun anOrphanFolderOfADeletedThreadIsStillFoundByANewProcess() = runBlocking {
        val files = TimedFileSystem()
        files.folder(buildThreadStorageId("b", "9"), metadata("9"))
        process(files).purgeThreadStorage("1", "b").getOrThrow()
        // An older generation of thread 2 left behind under a different folder name, after the first scan.
        files.folder("old_generation_of_2", metadata("2"))
        process(files).purgeThreadStorage("2", "b").getOrThrow()
        assertTrue(!files.delegate.exists("$base/old_generation_of_2"))
        assertTrue(files.delegate.exists("$base/${buildThreadStorageId("b", "9")}"))
    }
}
