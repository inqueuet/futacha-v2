package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.HISTORY_ARCHIVE_VERSION
import com.valoser.futacha.shared.model.HistoryArchiveEntry
import com.valoser.futacha.shared.model.HistoryArchiveManifest
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.HISTORY_ARCHIVE_DIRECTORY
import com.valoser.futacha.shared.repository.IMPORTED_HISTORY_DIRECTORY
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * External review 12-07: the selected import reads the archive the selection dialog showed (it picked again, and got
 * another archive when the history had changed meanwhile), and an archive in a format this app does not read is never
 * the one offered.
 */
class FutachaHistoryImportPickTest {
    private fun row(threadId: String) = ThreadHistoryEntry(
        threadId = threadId, boardId = "img", title = "スレ$threadId", titleImageUrl = "", boardName = "img",
        boardUrl = "https://may.2chan.net/img/res/$threadId.htm", lastVisitedEpochMillis = 1L, replyCount = 3
    )

    private suspend fun InMemoryFileSystem.archive(name: String, exportedAt: Long, threads: List<String>, version: Int = HISTORY_ARCHIVE_VERSION) {
        val manifest = HistoryArchiveManifest(
            archiveVersion = version, archiveId = name, exportedAtEpochMillis = exportedAt, entryCount = threads.size,
            entries = threads.map { HistoryArchiveEntry(snapshotId = "$name-$it", historyEntry = row(it)) }
        )
        writeString("$HISTORY_ARCHIVE_DIRECTORY/$name/manifest.json", Json.encodeToString(HistoryArchiveManifest.serializer(), manifest))
            .getOrThrow()
    }

    @Test fun theSelectedImportReadsTheArchiveTheDialogShowed() = runBlocking<Unit> {
        val fs = InMemoryFileSystem()
        val store = AppStateStore(FakePlatformStateStorage())
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        fs.archive("a", exportedAt = 10L, threads = listOf("1", "2"))
        fs.archive("b", exportedAt = 20L, threads = listOf("3"))
        val pick = FutachaHistoryImportPick()
        val preview = loadLatestFutachaHistoryArchivePreview(store, fs, pick)!!
        assertEquals("$HISTORY_ARCHIVE_DIRECTORY/a", preview.archiveDirectory)
        assertEquals(preview.archiveDirectory, pick.previewedArchiveDirectory)
        // Meanwhile 1 and 2 enter the history: a new pick would be b.
        store.setHistory(listOf(row("1"), row("2")))
        assertEquals("$HISTORY_ARCHIVE_DIRECTORY/b", findNextFutachaHistoryArchiveDirectory(store, fs))

        val message = importLatestFutachaHistoryArchive(
            store, fs, imported, selectedSnapshotIds = setOf("a-2"), archiveDirectory = pick.previewedArchiveDirectory
        )

        assertTrue(message.startsWith("履歴アーカイブを読み込みました: 1件"), message)
        assertTrue(store.history.first().none { it.threadId == "3" }, "nothing from b")
    }

    @Test fun anArchiveGoneSinceTheDialogIsNotReplacedByAnother() = runBlocking<Unit> {
        val fs = InMemoryFileSystem()
        val store = AppStateStore(FakePlatformStateStorage())
        val imported = SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
        fs.archive("a", exportedAt = 10L, threads = listOf("1"))
        fs.archive("b", exportedAt = 20L, threads = listOf("2"))

        val message = importLatestFutachaHistoryArchive(
            store, fs, imported, selectedSnapshotIds = setOf("gone-1"), archiveDirectory = "$HISTORY_ARCHIVE_DIRECTORY/gone"
        )

        assertEquals(buildFutachaHistoryArchiveMissingMessage(), message)
        assertTrue(store.history.first().isEmpty())
    }

    @Test fun anArchiveInANewerFormatIsNotOffered() = runBlocking<Unit> {
        val fs = InMemoryFileSystem()
        val store = AppStateStore(FakePlatformStateStorage())
        fs.archive("old", exportedAt = 10L, threads = listOf("1"))
        fs.archive("newer", exportedAt = 20L, threads = listOf("2", "3", "4"), version = HISTORY_ARCHIVE_VERSION + 1)

        assertEquals("$HISTORY_ARCHIVE_DIRECTORY/old", findNextFutachaHistoryArchiveDirectory(store, fs))
        assertEquals("$HISTORY_ARCHIVE_DIRECTORY/old", loadLatestFutachaHistoryArchivePreview(store, fs)?.archiveDirectory)
    }
}
