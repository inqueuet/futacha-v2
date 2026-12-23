package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.util.FaultyFileSystem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A legacy history that cannot be decoded is kept as a private file before it is read as empty: it was read as an empty
 * history, and the migration cleared it with no copy kept. When the copy cannot be written, the read fails instead.
 */
class UnreadableLegacyHistoryTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val damaged = """[{"threadId":"1","boardId":"b","title":"""

    @Test fun anUnreadableHistoryIsKeptBeforeItIsReadAsEmpty() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        var cleared = false
        val read = AppStateHistoryFileStore(files, json, "test").readHistorySnapshot(clearLegacyHistoryJson = { cleared = true }) { damaged }
        assertEquals(emptyList(), read)
        val kept = "$HISTORY_RESCUE_DIRECTORY/history-${historyRescueName(damaged)}.json"
        assertEquals(damaged, files.readString(kept).getOrThrow())
        // A second read keeps no second copy.
        val _ = AppStateHistoryFileStore(files, json, "again").readHistorySnapshot(clearLegacyHistoryJson = { cleared = true }) { damaged }
        assertEquals(1, files.listFiles(HISTORY_RESCUE_DIRECTORY).size)
        assertTrue(!cleared, "an empty history verifies no split store, so nothing is cleared here")
    }

    @Test fun aCopyThatCannotBeWrittenFailsTheRead() = runBlocking<Unit> {
        val probe = FaultyFileSystem()
        val _ = AppStateHistoryFileStore(probe, json, "probe").readHistorySnapshot(clearLegacyHistoryJson = null) { damaged }
        val writeStep = probe.log.indexOfFirst { ("writeBytes" in it || "writeString" in it) && HISTORY_RESCUE_DIRECTORY in it } + 1
        assertTrue(writeStep > 0, "the copy is written: ${probe.log}")
        val files = FaultyFileSystem().apply { failAt = writeStep }
        val read = runCatching { AppStateHistoryFileStore(files, json, "test").readHistorySnapshot(clearLegacyHistoryJson = null) { damaged } }
        assertTrue(read.isFailure, "the read fails, so nothing is written over the history: ${read.getOrNull()}")
    }
}
