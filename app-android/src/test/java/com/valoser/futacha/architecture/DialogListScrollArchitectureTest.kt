package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An AlertDialog, or a Popup, does not scroll by itself: on a low screen, in landscape or with large text, what stands past
 * its height was cut off and could not be pressed. A dialog that holds controls or a list scrolls as a whole; a list with a
 * limit of its own is not enough when a control stands after it (it takes the height, and the control gets none), unless
 * the list takes only what the rest leaves (`weight`). A menu in a Popup scrolls too, at every size.
 *
 * It looked only for `.forEach` in the dialog's own words: rows written one by one, a list drawn by a called function, a
 * wrapping row (which does not scroll) and every popup passed.
 */
class DialogListScrollArchitectureTest {
    private val list = Regex("""\.forEach(?:Indexed)?\b|\brepeat\s*\(""")
    private val control = Regex(
        """\b(?:TextButton|Button|OutlinedButton|TextField|OutlinedTextField|Checkbox|Switch|Slider|RadioButton|IconButton|FilterChip)\s*[({]""" +
            """|\b(?:clickable|toggleable|selectable)\b""",
    )
    private val textBody = Regex("""\btext\s*=\s*(?:\w+\s*\{\s*|if [^{]*)?\{""")
    private val rootColumn = Regex("""\bColumn\s*(?:\(([^{]*?)\)\s*)?\{""")
    private val scroller = Regex("""\b(?:LazyColumn|LazyVerticalGrid)\s*(?:\([^{]*?\)\s*)?\{|\w+\s*\([^{]*?\bverticalScroll\([^{]*?\)\s*\{""")

    /** A column handed its content as an argument (`Column(Modifier.verticalScroll(s), content = content)`). */
    private val givenScroller = Regex("""\bColumn\s*\([^{]*?\bverticalScroll\([^{]*?\bcontent\s*=""")

    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == '(' || code[i] == '{') depth++
            else if (code[i] == ')' || code[i] == '}') { depth--; if (depth == 0) return i }
        }
        return code.length
    }

    private fun dialogs(code: String): List<String> = Regex("""\bAlertDialog\s*\(""").findAll(code).mapNotNull { call ->
        val arguments = code.substring(call.range.last, close(code, call.range.last))
        val body = textBody.find(arguments) ?: return@mapNotNull null
        arguments.substring(body.range.last, close(arguments, body.range.last))
    }.toList()

    /** What a popup the person presses shows (a notice, not focusable, has nothing past its height to reach). */
    private fun menus(code: String): List<String> = Regex("""\bPopup\s*\(""").findAll(code).mapNotNull { call ->
        val end = close(code, call.range.last)
        if ("focusable = true" !in code.substring(call.range.last, end)) return@mapNotNull null
        val open = code.indexOf('{', end).takeIf { it >= 0 && code.substring(end + 1, it).isBlank() } ?: return@mapNotNull null
        code.substring(open, close(code, open))
    }.toList()

    private fun holdsMore(body: String, listing: Set<String>) = body.contains(list) ||
        (rootColumn.containsMatchIn(body) && body.contains(control)) ||
        Regex("""(?<![\w.])([A-Z]\w+)\s*\(""").findAll(body).any { it.groupValues[1] in listing }

    private fun scrollsWhole(body: String): Boolean {
        if (rootColumn.find(body)?.groupValues?.get(1)?.contains(Regex("""\bverticalScroll\b""")) == true) return true
        val scrollers = scroller.findAll(body).toList()
        return scrollers.isNotEmpty() && scrollers.all { s ->
            "weight(" in s.value || !body.substring(minOf(close(body, s.range.last), body.length)).contains(control)
        }
    }

    private fun fixed(code: String, listing: Set<String> = emptySet()) =
        dialogs(code).count { holdsMore(it, listing) && !scrollsWhole(it) } +
            menus(code).count { it.contains(Regex("""if \([^)]*\) Modifier else Modifier\.verticalScroll""")) || !(it.contains(scroller) || it.contains(givenScroller)) }

    /** The composables that draw a list in a plain column: a dialog that calls one holds that list. */
    private fun listing(codes: List<String>): Set<String> = codes.flatMap { code ->
        Regex("""@Composable\s+(?:internal |private )?fun ([A-Z]\w+)\s*\(""").findAll(code).mapNotNull { f ->
            val end = close(code, f.range.last)
            val open = code.indexOf('{', end).takeIf { it >= 0 && it - end < 4 } ?: return@mapNotNull null
            val body = code.substring(open, close(code, open))
            f.groupValues[1].takeIf { Regex("""\bColumn\b""").containsMatchIn(body) && body.contains(list) && !body.contains(scroller) && "AlertDialog" !in body }
        }.toList()
    }.toSet()

    @Test fun aDialogThatHoldsControlsScrollsAsAWhole() {
        val codes = ProductionCode.files.filter { it.extension == "kt" }.map { it.nameWithExtension to blankCommentsAndStrings(it.text) }
        val listing = listing(codes.map { it.second })
        assertTrue("the composables that draw a list were found: ${listing.size}", listing.size >= 5)
        val seen = codes.sumOf { (_, code) -> dialogs(code).count { holdsMore(it, listing) } }
        assertTrue("the dialogs with controls were found: $seen", seen >= 70)
        assertTrue("the menus were found", codes.sumOf { (_, code) -> menus(code).size } >= 5)
        val found = codes.associate { (name, code) -> name to fixed(code, listing) }.filterValues { it > 0 }
        assertEquals("a dialog or a menu whose last controls cannot be reached on a low window", emptyMap<String, Int>(), found)
    }

    @Test fun theRuleSeesTheForms() {
        fun dialog(body: String) = "AlertDialog(onDismissRequest = {}, text = { $body })"
        val scroll = "Column(Modifier.verticalScroll(s))"
        assertEquals(1, fixed(dialog("Column { all.forEach { Text(it) } }")))
        assertEquals(0, fixed(dialog("$scroll { all.forEach { Text(it) } }")))
        assertEquals(0, fixed(dialog("Text(message)")))
        assertEquals("rows one by one", 1, fixed(dialog("Column { Row(Modifier.clickable { a() }) { } }")))
        assertEquals("a wrapping row", 1, fixed(dialog("Column { FlowRow { all.forEach { Text(it) } } }")))
        assertEquals("a called list", 1, fixed(dialog("Circles(current) { }"), setOf("Circles")))
        assertEquals("a control after a list", 1, fixed(dialog("Column { LazyColumn(Modifier.heightIn(max = 9.dp)) { } TextButton({ }) { } }")))
        assertEquals("a list that takes the rest", 0, fixed(dialog("Column { LazyColumn(Modifier.weight(1f)) { } TextButton({ }) { } }")))
        fun menu(body: String) = "Popup(properties = PopupProperties(focusable = true)) { Surface { $body } }"
        assertEquals(1, fixed(menu("Column { TextButton({ }) { } }")))
        assertEquals(1, fixed(menu("Column(if (scale == 100) Modifier else Modifier.verticalScroll(s)) { }")))
        assertEquals(0, fixed(menu("$scroll { }")))
        assertEquals(0, fixed(menu("Column(modifier = Modifier.verticalScroll(s), content = content)")))
        assertEquals(1, fixed(menu("Column(modifier = Modifier, content = content)")))
        assertEquals(0, fixed("Popup(properties = PopupProperties(focusable = false)) { Text(notice) }"))
    }
}
