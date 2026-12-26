package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Work that goes on after its screen is gone tells its outcome where someone sees it. Its words written into a state the
 * screen remembers were seen by nobody once the person had left, and a request that failed was taken as done: such work
 * tells a `ScreenMessage`, which goes to the app's notices then. An upload is a send: what moves the app away waits.
 */
class ToldOutsideTheScreenArchitectureTest {
    private val lastingStart = Regex("""(?:[lL]astingWork|[lL]astingScope)(?:\.asScope)?\s*\.(?:launch\w*|async)\s*(?=[({])""")

    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == '(' || code[i] == '{') depth++
            else if (code[i] == ')' || code[i] == '}') { depth--; if (depth == 0) return i }
        }
        return code.length
    }

    /** The arguments and the block of the call whose name ends at [end]. */
    private fun partsOf(code: String, end: Int): List<IntRange> {
        if (code[end] == '{') return listOf(end..close(code, end))
        val closed = close(code, end)
        val block = Regex("""\s*\{""").matchAt(code, minOf(closed + 1, code.length))?.range?.last
        return listOf(end..closed) + listOfNotNull(block?.let { it..close(code, it) })
    }

    private fun untold(code: String): List<String> {
        val held = Regex("""\bva[lr] (\w+)(?:: String\?)? (?:by|=) remember(?:Saveable)?\b[^\n]*?(?:mutableStateOf(?:<String\?>|\(null as String\?)|TimedShowState<String>)""")
            .findAll(code).map { it.groupValues[1] }.toSet() +
            // A screen message's own words, written past its `tell`: they are seen on the screen only.
            Regex("""\bvar (\w+) by \w+\.state\b""").findAll(code).map { it.groupValues[1] }
        if (held.isEmpty()) return emptyList()
        val lasting = lastingStart.findAll(code).flatMap { partsOf(code, it.range.last + 1) }.toList()
        // A screen's own helper that runs the block it is given on lasting work (`fun perform(block)`).
        // Its parameters are read by counting brackets: a regex that repeats a group for each character overflows its stack.
        val helpers = Regex("""\bfun (\w+)\(""").findAll(code).filter { helper ->
            val open = helper.range.last
            val block = Regex("""\b(\w+): suspend \(\)""").find(code.substring(open, close(code, open))) ?: return@filter false
            val end = open + block.range.last
            val called = Regex("""\b${block.groupValues[1]}\(\)""")
            lasting.any { it.first in end..end + 1500 && called.containsMatchIn(code.substring(it.first, it.last)) }
        }.map { it.groupValues[1] }.toSet()
        val given = helpers.flatMap { name ->
            Regex("""(?<!fun )\b$name\s*(?=[({])""").findAll(code).flatMap { partsOf(code, it.range.last + 1) }
        }
        return held.filter { name ->
            val told = Regex("""(?<![\w.])$name(?:\.value)?\s*=(?!=)(?!\s*null\b)""")
            (lasting + given).any { told.containsMatchIn(code.substring(it.first, minOf(it.last + 1, code.length))) }
        }
    }

    @Test fun lastingWorkTellsItsOutcomeWhereItIsSeen() {
        val found = ProductionCode.files.filter { "/ui/" in it.path }
            .flatMap { file -> untold(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" } }
        assertEquals("words written into a state that goes with the screen", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val state = "var message by remember { mutableStateOf<String?>(null) }\n"
        assertEquals(listOf("message"), untold(state + "lastingWork.launch { try { save() } catch (e: Exception) { message = e.message } }"))
        assertEquals("the failure's own step", listOf("message"), untold(state + "lastingWork.asScope.launchCompatScreenAction(\"x\", { message = \"\" }) { save() }"))
        assertEquals("a helper", listOf("message"), untold(state +
            "fun action(block: suspend () -> Unit) { lastingWork.launch { block() } }\nButton { action { save(); message = \"\" } }"))
        assertEquals("past the message's tell", listOf("message"),
            untold("val messages = rememberScreenMessage()\nvar message by messages.state\nlastingWork.launch { save(); message = \"\" }"))
        assertEquals(emptyList<String>(), untold(state + "message = \"\"; lastingWork.launch { save(); messages.tell(\"\"); message = null }"))
    }

    /** A search that repeats a group for each character takes stack for each: a long list of parameters ended it. */
    @Test fun aHelperWithALongListOfParametersIsReadToo() {
        val state = "var message by remember { mutableStateOf<String?>(null) }\n"
        val many = (1..5_000).joinToString("") { "p$it: (Int) -> Unit, " }
        assertEquals(listOf("message"), untold(state +
            "fun action(${many}block: suspend () -> Unit) { lastingWork.launch { block() } }\nButton { action { save(); message = \"\" } }"))
        assertEquals("not a helper", emptyList<String>(), untold(state +
            "fun action(${many}block: () -> Unit) { lastingWork.launch { save() } }\nButton { action { message = \"\" } }"))
    }

    /** Every screen that uploads to あぷ小 counts it as a send (`ReportPostingInFlight`): a link opened meanwhile cut it. */
    @Test fun anUploadCountsAsASend() {
        val uploads = ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) }
            .filter { (_, code) -> Regex("""(?<!fun )\b(?:uploadCompatUps\(|uploadUps\??\.let)""").containsMatchIn(code) }
        assertTrue("the uploads were found: ${uploads.map { it.first }}", uploads.size >= 6)
        val uncounted = uploads.filter { (name, code) -> name !in HANDED_ON && !counted.containsMatchIn(code) }.map { it.first }
        assertEquals("uploads a move of the app cuts", emptyList<String>(), uncounted)
        assertEquals("hands the upload to a screen that counts it", HANDED_ON, uploads.map { it.first }.filter { it in HANDED_ON }.toSet())
    }

    private val counted = Regex("""ReportPostingInFlight\((?:\w+ \|\| )?(?:\w*UploadInProgress|upsBusy|(?:state\.)?busy)\)""")

    private companion object {
        val HANDED_ON = setOf("FtutterAppHosts.kt")
    }
}
