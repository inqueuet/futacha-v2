package com.valoser.futacha.shared.ui.board

import androidx.compose.ui.text.TextStyle
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import androidx.compose.ui.unit.TextUnit
import com.valoser.futacha.shared.ui.board.thread.resolveThreadTextSizeTokens

internal fun TextStyle.withThreadTextSize(
    bodyTextSize: ThreadBodyTextSize,
    fallbackFontSize: TextUnit,
    fallbackLineHeight: TextUnit
): TextStyle {
    val tokens = resolveThreadTextSizeTokens(
        size = bodyTextSize,
        standardFontSize = fontSize,
        standardLineHeight = lineHeight,
        fallbackFontSize = fallbackFontSize,
        fallbackLineHeight = fallbackLineHeight
    )
    return copy(fontSize = tokens.fontSize, lineHeight = tokens.lineHeight)
}
