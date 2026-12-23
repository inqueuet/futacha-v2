package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * toshiaki's catalog list is shown only through `showIfAsked(order, …)`, with the order the load was made for. The order
 * asked for now (`askedOrder`) is read by that part alone: a load that passed the asked order instead of its own would
 * show its list under any order, which is the bug the part exists to stop (an earlier order's refresh replaced the list
 * of the order just picked). The list itself has no public setter, so no other write compiles.
 */
class ToshiakiCatalogShownOrderArchitectureTest {
    @Test fun onlyThePartReadsTheOrderAskedForNow() {
        val reads = ProductionCode.files.filter { it.extension == "kt" && it.name != "ToshiakiCatalogStates" }.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            Regex("""\baskedOrder\b(?!\s*=[^=])""").findAll(code).map { "${file.name}:${code.substring(0, it.range.first).count { c -> c == '\n' } + 1}" }.toList()
        }
        assertEquals("the order asked for now is read outside showIfAsked", emptyList<String>(), reads)
        val sets = ProductionCode.files.filter { it.extension == "kt" }.sumOf { file ->
            Regex("""\baskedOrder\s*=[^=]""").findAll(blankCommentsAndStrings(file.text)).count()
        }
        assertTrue("the screen no longer says what order is asked: the rule above checks nothing", sets >= 1)
    }
}
