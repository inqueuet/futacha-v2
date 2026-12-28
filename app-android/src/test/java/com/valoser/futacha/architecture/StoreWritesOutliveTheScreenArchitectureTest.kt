package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every write of the shared store (`ClassicStore`) is sorted here: a write a person asks for carries `@OutlivesTheScreen`,
 * so Lint (`WorkOutlivingTheScreen`) fails it launched on a screen's own scope, an effect or a composable; the others
 * are listed with why they are not marked. Before, none was marked: an NG rule, a board, a closed tab or a history
 * delete asked on a screen ran on that screen's scope, and leaving the screen, the catalog or the mode cut it short (an
 * NG asked with a del was never written when the catalog was left).
 */
class StoreWritesOutliveTheScreenArchitectureTest {
    @Test fun everyStoreWriteIsMarkedOrListed() {
        val text = ProductionCode.files.single { it.path.endsWith("classic/ClassicStore.kt") }.text
        assertEquals("store writes neither marked nor listed", emptyList<String>(), unsorted(text))
        assertEquals("listed writes that are marked after all, or gone", emptyList<String>(), stale(text))
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = "interface ClassicStore {\n    suspend fun upsertNgRule(rule: ClassicNgRule): Boolean\n    suspend fun deleteNgRule(ruleId: String)\n}\n"
        assertEquals(listOf("deleteNgRule", "upsertNgRule"), unsorted(earlier))
        val marked = "interface ClassicStore {\n    @com.valoser.futacha.shared.util.OutlivesTheScreen\n    suspend fun upsertNgRule(rule: ClassicNgRule): Boolean\n}\n"
        assertTrue(unsorted(marked).isEmpty())
    }

    private fun writes(text: String): Map<String, Boolean> =
        WRITE.findAll(text).associate { it.groupValues[2] to (it.groupValues[1].isNotBlank()) }

    private fun unsorted(text: String): List<String> =
        writes(text).filter { (name, marked) -> !marked && name !in NOT_MARKED }.keys.sorted()

    private fun stale(text: String): List<String> {
        val all = writes(text)
        return NOT_MARKED.keys.filter { all[it] != false }.sorted()
    }

    companion object {
        private val WRITE = Regex(
            """(@com\.valoser\.futacha\.shared\.util\.OutlivesTheScreen\s+)?suspend fun (?:ClassicStore\.)?((?:save|delete|upsert|replace|remove|add|update|close|restore|clear|import|enqueue|record|mark|forget|claim|release|reassign|split|maintain|recover|open|move)\w*)\("""
        )

        /** Writes not marked, each with why. */
        private val NOT_MARKED = mapOf(
            // Written by the app's own work, not asked by a person on a screen.
            "importModernBoards" to "a migration at start",
            "importModernHistory" to "a migration at start",
            "upsertHistory" to "a visit, written as the thread is read",
            "updateHistoryIfPresent" to "a visit, written as the thread is read",
            "recordHistoryVisit" to "a visit, written as the thread is read",
            "forgetHistoryTombstones" to "the store's own clean-up",
            "saveThreadSnapshot" to "a load's cache",
            "markOwnPostDeleted" to "follows a delete inside lasting work already",
            "saveSharedThreadSnapshot" to "a load's cache",
            "clearThreadSnapshotCache" to "a cache",
            "updateScrollAnchor" to "a position, written as the person scrolls",
            "updateWorkspace" to "a position, written as the person moves",
            "saveCatalogSnapshot" to "a load's cache",
            "saveCatalogSnapshotAfter" to "a load's cache",
            "recordDroppedCatalogItems" to "a load's record, written on the app's work",
            "saveSharedData" to "the modes' shared copy, kept by its owner",
            "replaceTabViews" to "the modes' shared copy, kept by its owner",
            "removeUnreferencedMarkers" to "the store's own clean-up",
            "saveImagePhashes" to "a cache",
            "importSettingsBackup" to "a restore, run by its own lasting part",
            "enqueueArchiveReport" to "the archive report outbox, run by its worker",
            "maintainArchiveReportOutbox" to "the archive report outbox, run by its worker",
            "recoverStaleArchiveReports" to "the archive report outbox, run by its worker",
            "claimArchiveReportBatch" to "the archive report outbox, run by its worker",
            "reassignSendingArchiveReportBatch" to "the archive report outbox, run by its worker",
            "splitSendingArchiveReportBatch" to "the archive report outbox, run by its worker",
            "markArchiveReportAccepted" to "the archive report outbox, run by its worker",
            "markArchiveReportRetry" to "the archive report outbox, run by its worker",
            "markArchiveReportBatchForSplit" to "the archive report outbox, run by its worker",
            "releaseArchiveReportBatch" to "the archive report outbox, run by its worker",
            "markArchiveReportAbandoned" to "the archive report outbox, run by its worker",
            "clearArchiveReportOutbox" to "the archive report outbox, run by its worker",
        )
    }
}
