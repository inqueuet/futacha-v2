package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a button checks by being enabled is checked again where it is done: a second press, or a back gesture, comes
 * before the next frame. The end of a list is taken off with `removeLastOrNull()` (`removeAt(lastIndex)` crashed on a
 * list the first press had emptied), and a limit is kept by the document that has it.
 */
class ListEndArchitectureTest {
    private val lastByIndex = Regex("""\.?removeAt\(\s*(?:[\w.]+\.)?lastIndex\s*\)""")
    private val addedOutside = Regex("""\bregions\s*(?:\+=?|\.plus\()""")

    @Test fun theEndOfAListIsTakenOffInAFormThatAllowsAnEmptyOne() {
        assertTrue(lastByIndex.containsMatchIn("layers.removeAt(layers.lastIndex)") && lastByIndex.containsMatchIn("removeAt(lastIndex)"))
        assertEquals(emptyList<String>(), found(lastByIndex) { true })
    }

    @Test fun regionsAreAddedByTheirDocumentsOnly() {
        assertTrue(addedOutside.containsMatchIn("copy(regions = regions + next)"))
        assertEquals(emptyList<String>(), found(addedOutside) { "/ui/" in it })
        assertTrue(found(addedOutside) { "/ui/" !in it }.isNotEmpty())
    }

    /** A press that is asked for a second time stands for the whole post, never a part of it. */
    @Test fun aSendConfirmedAgainIsConfirmedWhole() {
        val sheet = ProductionCode.files.single { it.nameWithExtension == "FtutterPost.kt" }.text
        assertTrue("FtutterUnkeptPost(posted, aimogeExtras.pictures)" in sheet && "if (sendUnkept != whole) {" in sheet)
    }

    private fun found(pattern: Regex, at: (String) -> Boolean): List<String> = ProductionCode.files
        .filter { at(it.path.replace('\\', '/')) && pattern.containsMatchIn(AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(it.text)) }
        .map { it.nameWithExtension }
}
