package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A reply draft's row hangs on its tab's row by a cascading foreign key, so whatever removes a tab row removes the
 * person's unsent words and picture with it. The limit's trim did that to tabs the person never closed, and a close
 * kept no draft in its record for the undo.
 *
 * The rule: a tab row is removed only by `deleteTabAndRetainSnapshot`, which takes a `TabDraftFate` (the draft is in
 * the closed-tab record, holds nothing unsent, or the row is gone already) and checks it in the same transaction. A
 * draft row is removed only by `removeDraftRow` (the person's discard, a sent post, or a mode's mirror of its own row). A board row, whose
 * removal cascades to its tabs, is removed only where the person deletes the board, where the repair has moved its tabs,
 * and as an app-only row on the condition that no tab hangs on it.
 * `TabDraftSurvivalTest` tries every way the store removes a tab.
 */
class TabRowRemovalArchitectureTest {
    private val sources by lazy { ProductionCode.files.map { it.nameWithExtension to it.text } }

    private fun sites(table: String): List<String> {
        val pattern = Regex("""(?i)(?:\bdelete\s*\(\s*"$table"|DELETE\s+FROM\s+$table\b)""")
        return sources.flatMap { (name, text) -> pattern.findAll(text).map { name }.toList() }.sorted()
    }

    @Test
    fun aTabRowIsRemovedOnlyWhereItsDraftsFateIsChecked() =
        assertEquals(listOf("ClassicTabRows.kt"), sites("compat_tab"))

    @Test
    fun aDraftRowIsRemovedOnlyByRemoveDraftRow() =
        assertEquals(listOf("ClassicTabRows.kt"), sites("compat_reply_draft"))

    @Test
    fun aBoardRowIsRemovedOnlyByTheBoardDeleteTheRepairAndAnAppOnlyRowWithoutTabs() {
        assertEquals(listOf("AndroidCompatibilityStore.kt", "AndroidCompatibilityStore.kt", "ClassicAppBoardRows.kt"), sites("compat_board"))
        val appRows = sources.single { it.first == "ClassicAppBoardRows.kt" }.second
        assertEquals(
            "the app-only row goes only while no tab hangs on it", true,
            Regex("""if \(!boardHoldsTabs\(sql, key\)\) \{(?:\n[^\n]*){0,2}\n\s*written \+= sql\.delete\("compat_board"""").containsMatchIn(appRows)
        )
    }
}
