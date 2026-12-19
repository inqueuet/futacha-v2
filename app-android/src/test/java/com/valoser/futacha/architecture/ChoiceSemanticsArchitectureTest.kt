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
