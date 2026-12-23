package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A dialog that waits for a load is held by `DialogWithLoad`, the one owner of the dialog and of its load: every change of
 * the dialog cancels the load, so a slow load never opens a dialog that was closed, replaced or turned off meanwhile.
 * A `LatestOnlyLoad` held next to a dialog state of its own let a write that forgot the cancel do exactly that.
 *
 * The other holders are the ftutter thread's, none of them a dialog's: the list of pictures its viewer opens with, its
 * reply popups, and the conversation its viewer shows. Each tap starts the load again (a newer tap cancels the older
 * one), and what it brings is dropped when the thread's list or the viewer's picture is no longer the one asked about.
 */
class DialogLoadOwnerArchitectureTest {
    private val holders = mapOf("DialogWithLoad.kt" to 1, "FtutterThread.kt" to 2, "FtutterMedia.kt" to 1)

    private val made = Regex("""\bLatestOnlyLoad\(\)""")

    private fun blankComments(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("""(?m)(^|\s)//[^\n]*"""), "$1")

    private fun count(text: String) = made.findAll(blankComments(text)).count()

    @Test
    fun aLoadIsMadeOnlyByTheDialogOwner() {
        val now = ProductionCode.files.groupBy { it.nameWithExtension }
            .mapValues { (_, files) -> files.sumOf { count(it.text) } }.filterValues { it > 0 }
        assertEquals(holders, now)
    }

    @Test
    fun theRuleFindsALoad() {
        assertEquals(1, count("internal val importPreviewLoad = LatestOnlyLoad()"))
        assertEquals(1, count("val load = remember { com.valoser.futacha.shared.ui.board.boards.LatestOnlyLoad() }"))
        assertEquals(0, count("// LatestOnlyLoad() in a comment"))
        assertEquals(0, count("internal class LatestOnlyLoad {"))
    }
}
