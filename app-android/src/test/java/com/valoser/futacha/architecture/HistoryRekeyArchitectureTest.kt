package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A history row's board id is part of its key. A row changed to another board through `updateHistory` is a new row
 * there, and is refused when its visit is older than the last clear or a dropped deletion: moving あいもげ's boards lost
 * such rows. Only `rekeyHistory` moves a row; every place that copies something with another board id is listed with why
 * it moves no stored row.
 */
class HistoryRekeyArchitectureTest {
    private companion object {
        val REKEY = Regex("""\.copy\([^)]*\bboard(Id|Url)\s*=""")
        val TABLE = mapOf(
            "FutaberStoredState.kt" to "a favourite of ふたばー風, not a history row",
            "ClassicDataSharing.kt" to "a row of としあき(仮) named by the board here before it is brought in",
            "HistoryRefreshArchiveSupport.kt" to "the address of an archive put back on the row's own board: its board id stays",
            "HistoryEntrySupport.kt" to "two rows of one thread merged: a blank board takes the other's",
            "BoardUtils.kt" to "the row of the page just read, found by the same thread and board",
            "FutaberThreadSupport.kt" to "the row of a thread as it is opened: the registered board's own name and address",
            "FtutterBackupImport.kt" to "a row of an ふたったー backup named by the board here before it is brought in",
            "AimogeBoardsMigration.kt" to "the row handed to rekeyHistory",
        )
    }

    @Test fun aRowMovesToAnotherBoardOnlyThroughRekeyHistory() {
        val found = ProductionCode.files.filter { it.extension == "kt" && REKEY.containsMatchIn(it.text) }.map { it.nameWithExtension }.toSet()
        assertEquals("files that copy with another board id and are not listed", emptySet<String>(), found - TABLE.keys)
        assertEquals("listed files that no longer do", emptySet<String>(), TABLE.keys - found)
        val stage = ProductionCode.files.single { it.nameWithExtension == "AimogeBoardsMigration.kt" }.text
        assertEquals("the boards' move uses rekeyHistory alone", listOf("rekeyHistory"),
            Regex("""stateStore\.(rekeyHistory|updateHistory|restoreHistory|setHistory)\b""").findAll(stage).map { it.groupValues[1] }.toList())
    }
}
