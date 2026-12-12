package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.HISTORY_ARCHIVE_VERSION
import com.valoser.futacha.shared.model.HistoryArchiveEntry
import com.valoser.futacha.shared.model.HistoryArchiveFile
import com.valoser.futacha.shared.model.HistoryArchiveFileKind
import com.valoser.futacha.shared.model.HistoryArchiveManifest
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.HISTORY_ARCHIVE_DIRECTORY
import com.valoser.futacha.shared.repository.HistoryArchiveImportRequest
import com.valoser.futacha.shared.repository.IMPORTED_HISTORY_DIRECTORY
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.historyArchiveManifestProblem
import com.valoser.futacha.shared.repository.importHistoryArchive
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Phase 14 stage 2 (12-C1): the archives offered for import (the pick and the preview) and the import itself judge an
 * archive by the one function, historyArchiveManifestProblem: an archive is offered exactly when the import would take
 * it, and the import's error is that function's reason. Before, the last three cases were offered (the pick even
 * preferred them for their rows) and then refused by the import.
 */
class HistoryArchiveOneJudgmentTest {
    private fun row(threadId: String) = ThreadHistoryEntry(
        threadId = threadId, boardId = "img", title = "スレ$threadId", titleImageUrl = "", boardName = "img",
        boardUrl = "https://may.2chan.net/img/res/$threadId.htm", lastVisitedEpochMillis = 1L, replyCount = 3
    )

    private fun entry(id: String, files: List<HistoryArchiveFile> = emptyList()) =
        HistoryArchiveEntry(snapshotId = id, historyEntry = row(id), payloadFiles = files)

    private fun file(path: String, size: Long = 10L) = HistoryArchiveFile(path, size, HistoryArchiveFileKind.IMAGE)

    private fun manifest(entries: List<HistoryArchiveEntry>, count: Int = entries.size, version: Int = HISTORY_ARCHIVE_VERSION, total: Long = 0L) =
        HistoryArchiveManifest(archiveVersion = version, archiveId = "a", exportedAtEpochMillis = 1L, entryCount = count,
            totalPayloadBytes = total, entries = entries)

    private val cases: List<Pair<String, HistoryArchiveManifest>> = listOf(
        "normal" to manifest(listOf(entry("1"), entry("2"))),
        "a newer format" to manifest(listOf(entry("1")), version = HISTORY_ARCHIVE_VERSION + 1),
        "a wrong entry count" to manifest(listOf(entry("1"), entry("2")), count = 3),
        "a duplicate snapshot id" to manifest(listOf(entry("1"), entry("1"))),
        "too many files in an entry" to manifest(listOf(entry("1", List(10_001) { file("f$it.jpg") }))),
        // Checked by the import only, before 12-C1:
        "an unsafe payload path" to manifest(listOf(entry("1", listOf(file("../out.jpg"))))),
        "a file over the size limit" to manifest(listOf(entry("1", listOf(file("big.jpg", 33L * 1024 * 1024))))),
        "a declared total that does not match" to manifest(listOf(entry("1", listOf(file("a.jpg", 10L)))), total = 11L),
    )

    @Test fun bothEntrancesJudgeEveryArchiveAlike() = runBlocking<Unit> {
        val reasons = cases.map { (name, manifest) ->
            val fs = InMemoryFileSystem()
            val store = AppStateStore(FakePlatformStateStorage())
            val dir = "$HISTORY_ARCHIVE_DIRECTORY/a"
            fs.writeString("$dir/manifest.json", Json.encodeToString(HistoryArchiveManifest.serializer(), manifest)).getOrThrow()
            val reason = historyArchiveManifestProblem(manifest)

            val offered = findNextFutachaHistoryArchiveDirectory(store, fs)
            val previewed = loadLatestFutachaHistoryArchivePreview(store, fs)?.archiveDirectory
            val imported = importHistoryArchive(fs, SavedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY),
                HistoryArchiveImportRequest(dir))

            if (reason == null) {
                assertEquals(dir, offered, name); assertEquals(dir, previewed, name)
                assertNull(imported.exceptionOrNull(), name)
            } else {
                assertNull(offered, name); assertNull(previewed, name)
                assertEquals(reason, imported.exceptionOrNull()?.message, name)
            }
            name to reason
        }
        assertEquals(
            listOf(
                "normal" to null,
                "a newer format" to "History archive format version ${HISTORY_ARCHIVE_VERSION + 1} is not supported " +
                    "(this app reads versions 1 to $HISTORY_ARCHIVE_VERSION)",
                "a wrong entry count" to "History archive entry count is inconsistent",
                "a duplicate snapshot id" to "History archive contains duplicate snapshots",
                "too many files in an entry" to "History archive entry contains too many files",
                "an unsafe payload path" to "History archive contains an invalid payload path",
                "a file over the size limit" to "History archive contains an invalid file size",
                "a declared total that does not match" to "History archive payload size is inconsistent",
            ),
            reasons
        )
    }
}
