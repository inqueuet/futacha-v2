package com.valoser.futacha.shared.util

import kotlin.math.roundToInt

/**
 * [fraction] of a whole as a percentage to show, 0..100: rounded, and 100 only for the whole itself (a download at 99.7 %
 * is not done). `(fraction * 100).toInt()` cut 0.29 to 28, as the product lies just under the number it stands for; a
 * structural test keeps the cut form out.
 */
fun wholePercent(fraction: Double): Int = when {
    fraction.isNaN() || fraction <= 0.0 -> 0
    fraction >= 1.0 -> 100
    else -> (fraction * 100).roundToInt().coerceAtMost(99)
}
