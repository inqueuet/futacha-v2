package com.valoser.futacha.shared.ui

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ChipColors
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

/** One of several (a radio button) or on and off by itself (a check box). */
enum class ChoiceKind { ONE_OF, ON_OFF }

/**
 * A row or a cell that is chosen by a tap and shows a mark when chosen. Its state reaches TalkBack and the other
 * accessibility services with the role (2026-12-15: the layout chips, the thread sheet's filters and the ふたったー風
 * drawer's checks drew a ✓ or a box that nothing but the eye could read). Whether it is chosen, whether it can be used
 * and what it does are all required: a choice cannot be made without saying them. The look is the caller's.
 * ChoiceSemanticsArchitectureTest fails a ✓ or a box drawn in a function that does not say its state.
 */
fun Modifier.choice(selected: Boolean, enabled: Boolean, kind: ChoiceKind, onChoose: () -> Unit): Modifier = when (kind) {
    ChoiceKind.ONE_OF -> selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onChoose)
    ChoiceKind.ON_OFF -> toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onChoose() })
}

/** A chip of a choice among several, with a ✓ when chosen: the chosen state is said as [choice] says it. */
@Composable
fun ChoiceChip(label: String, selected: Boolean, enabled: Boolean, colors: ChipColors, onSelect: () -> Unit) {
    AssistChip(
        onClick = onSelect,
        enabled = enabled,
        label = { Text(label) },
        leadingIcon = if (selected) {
            { Icon(Icons.Rounded.Check, contentDescription = null) }
        } else {
            null
        },
        colors = colors,
        modifier = Modifier.semantics { this.selected = selected },
    )
}
