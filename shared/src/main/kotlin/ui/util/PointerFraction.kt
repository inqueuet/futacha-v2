package com.valoser.futacha.shared.ui.util

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

/**
 * [x], [y] as fractions of [size], or null while it has no area (a pane being resized, a window being split): a
 * division by 0 put NaN into an edit, and no later step took it out (GestureMathArchitectureTest).
 */
fun pointerFraction(x: Float, y: Float, size: IntSize): Offset? =
    if (size.width <= 0 || size.height <= 0) null else Offset(x / size.width, y / size.height).takeIf { it.x.isFinite() && it.y.isFinite() }
