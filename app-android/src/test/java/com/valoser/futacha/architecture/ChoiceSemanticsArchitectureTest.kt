package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A ✓, a check box or a radio mark drawn to show a choice is also said to the accessibility services (2026-12-15: the
 * layout chips, the thread sheet's filters and the ふたったー風 drawer drew the mark for the eye only). The function
 * that draws the mark says the state too: through Modifier.choice or ChoiceChip (ChoiceParts.kt), selectable,
 * toggleable, or a role of radio button or check box with `selected` in its semantics.
 *
 * The platform's own Checkbox, RadioButton and Switch say nothing either once their handler is null (the row takes the
 * tap): then what takes the tap says the state, in its own argument list (2026-12-22: seven rows only had `clickable`).
 */
class ChoiceSemanticsArchitectureTest {
    private val mark = Regex("""\bIcons\.(?:Rounded|Default|Filled|Outlined|Sharp|TwoTone)\.(?:Check|CheckBox|CheckBoxOutlineBlank|RadioButtonChecked|RadioButtonUnchecked)\b""")
    /** Words that only say a state to the accessibility services ("selected = " alone is also an ordinary variable). */
    private val says = Regex("""\.choice\(|\bselectable\(|\btoggleable\(|\bRole\.RadioButton\b|\bRole\.Checkbox\b|\bthis\.selected\s*=""")

    /** Each top-level function of [text] with its name: from one `fun` at the start of a line to the next. */
    private fun functions(text: String): List<Pair<String, String>> {
        val starts = Regex("""(?m)^(?:@\w+(?:\([^)]*\))?\s+)*(?:(?:private|internal|public)\s+)?fun\s+(?:[\w.<>, ]+\.)?(\w+)""").findAll(text).toList()
        return starts.mapIndexed { i, m -> m.groupValues[1] to text.substring(m.range.first, starts.getOrNull(i + 1)?.range?.first ?: text.length) }
    }

    private fun findings(file: String, text: String): List<String> = functions(blankCommentsAndStrings(text))
        .filter { (_, body) -> mark.containsMatchIn(body) && !says.containsMatchIn(body) }
        .map { (name, _) -> "$file: $name" }

    @Test fun everyDrawnChoiceSaysItsState() {
        val found = ProductionCode.files.flatMap { findings(it.nameWithExtension, it.text) }
        assertEquals("functions drawing a choice mark without saying its state", emptyList<String>(), found)
    }

    private val handlerless = Regex("""\b(Checkbox|RadioButton|Switch|TriStateCheckbox)\(""")
    private val nullHandler = Regex("""\bon(?:CheckedChange|Click)\s*=\s*(?:null\b|if\s*\([^()]*\)\s*null\b)""")
    private val takesTheTap = Regex("""\b(?:clickable|combinedClickable|toggleable|triStateToggleable|selectable|choice)\b|\bonClick\s*=""")
    private val saysInTheTap = Regex("""\b(?:toggleable|triStateToggleable|selectable|choice)\(|\bthis\.selected\s*=|\btoggleableState\s*=""")

    private fun closing(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) when (code[i]) { '(', '{' -> depth++; ')', '}' -> if (--depth == 0) return i }
        return code.length
    }

    /** The marks without a handler in [text] whose nearest tap taker around them does not say the state, by line. */
    private fun silentMarks(text: String): List<Int> {
        val code = blankCommentsAndStrings(text)
        return handlerless.findAll(code).filter { mark ->
            if (!nullHandler.containsMatchIn(code.substring(mark.range.last, closing(code, mark.range.last)))) return@filter false
            var depth = 0
            for (i in mark.range.first - 1 downTo 0) when (code[i]) {
                ')', '}' -> depth++
                '(', '{' -> if (depth > 0) depth-- else {
                    // The argument list this opens, or the one right before the block it opens.
                    val end = if (code[i] == '(') closing(code, i) else {
                        val before = code.substring(0, i).trimEnd()
                        if (!before.endsWith(")")) continue
                        before.length - 1
                    }
                    val start = if (code[i] == '(') i else opening(code, end)
                    if (Regex("""\bfun\s+[\w.]*$""").containsMatchIn(code.substring((start - 80).coerceAtLeast(0), start))) return@filter false
                    val arguments = code.substring(start, minOf(end + 1, code.length))
                    if (takesTheTap.containsMatchIn(arguments.replace(nullHandler, ""))) return@filter !saysInTheTap.containsMatchIn(arguments)
                }
            }
            false
        }.map { mark -> code.substring(0, mark.range.first).count { it == '\n' } + 1 }.toList()
    }

    private fun opening(code: String, close: Int): Int {
        var depth = 0
        for (i in close downTo 0) when (code[i]) { ')', '}' -> depth++; '(', '{' -> if (--depth == 0) return i }
        return 0
    }

    @Test fun aMarkWithoutAHandlerIsSaidByWhatTakesTheTap() {
        val marks = ProductionCode.files.sumOf { handlerless.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("only $marks marks: the rule looks at nothing", marks >= 60)
        val found = ProductionCode.files.flatMap { file -> silentMarks(file.text).map { "${file.nameWithExtension}:$it" } }
        assertEquals("marks whose row does not say the state", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheSilentRows() {
        assertEquals(listOf(2), silentMarks("Row(Modifier.fillMaxWidth().clickable { flip() }, verticalAlignment = Center) {\n Checkbox(checked = on, onCheckedChange = null)\n}"))
        assertEquals(listOf(1), silentMarks("DropdownMenuItem(text = { Text(label) }, leadingIcon = { Checkbox(checked = on, onCheckedChange = null) }, onClick = { flip() })"))
        assertEquals(emptyList<Int>(), silentMarks("ListItem(trailingContent = { Switch(checked = on, onCheckedChange = null) }, modifier = Modifier.toggleable(on) { set(it) })"))
        assertEquals(emptyList<Int>(), silentMarks("Row(Modifier.clickable { x() }) { Checkbox(checked = on, onCheckedChange = { set(it) }) }"))
    }

    @Test fun theRuleLooksAtSomething() {
        val drawing = ProductionCode.files.sumOf { f -> functions(blankCommentsAndStrings(f.text)).count { mark.containsMatchIn(it.second) } }
        assertTrue("only $drawing functions draw a choice mark: the rule looks at nothing", drawing >= 5)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            @Composable
            private fun FtutterDrawerCheck(label: String, checked: Boolean, modifier: Modifier, onClick: () -> Unit) {
                Row(modifier.clickable(onClick = onClick)) {
                    Icon(if (checked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank, contentDescription = null)
                }
            }

            @Composable
            internal fun GlobalSettingsCatalogMenuSection(placement: Placement) {
                val selected = placement == Placement.BAR
                AssistChip(onClick = {}, leadingIcon = { Icon(Icons.Rounded.Check, contentDescription = null) }, colors = placementChipColors(selected = selected))
            }

            @Composable
            internal fun FutaberTableCheckRow(selected: Boolean) {
                Row(Modifier.semantics(mergeDescendants = true) { this.selected = selected; role = Role.RadioButton }) {
                    if (selected) FutaberIcon(Icons.Outlined.Check, contentDescription = null)
                }
            }
        """.trimIndent()
        assertEquals(listOf("F.kt: FtutterDrawerCheck", "F.kt: GlobalSettingsCatalogMenuSection"), findings("F.kt", earlier))
    }
}
