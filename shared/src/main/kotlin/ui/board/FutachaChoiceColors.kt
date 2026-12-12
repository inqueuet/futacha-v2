package com.valoser.futacha.shared.ui.board

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.valoser.futacha.shared.ui.board.settings.FutachaChoiceColors

/**
 * Selected chips pair primaryContainer with onPrimaryContainer: Material's
 * primary/onSurface defaults drop to 1.2-1.4:1 on FutabaBlack's dark
 * container. Unselected chips keep their surface with onSurface.
 */
internal fun resolveFutachaChoiceColors(
    colors: ColorScheme,
    selected: Boolean,
    unselectedContainer: Color
): FutachaChoiceColors = if (selected) {
    FutachaChoiceColors(colors.primaryContainer, colors.onPrimaryContainer)
} else {
    FutachaChoiceColors(unselectedContainer, colors.onSurface)
}
