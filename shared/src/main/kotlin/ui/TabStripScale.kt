package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How large a mode's tab strip is drawn, the same steps in every mode (a person's request: the tabs were small in both
 * portrait and landscape). The standard size is each strip's own earlier look, so a person who never changes it sees
 * no difference.
 *
 * Each mode stores its choice under its own key (TabStripScaleSettingsTest lists them): futacha and toshiaki share
 * `compat.design.designTabSelectorScale`, ftutter `compat.ftutter.tabScale`, futaber `compat.futaber.tabScale`. Every tab
 * strip takes one without a default (TabStripScaleArchitectureTest), so a new strip decides where its size comes from.
 */
@JvmInline
value class TabStripScale private constructor(val percent: Int) {
    val factor: Float get() = percent / 100f

    /** As the settings show it: 標準, 125%, ... */
    val label: String get() = if (percent == STANDARD_PERCENT) STANDARD_LABEL else "$percent%"

    /** As it is stored: the percentage. */
    val stored: String get() = percent.toString()

    fun dp(base: Float): Dp = (base * factor).dp

    companion object {
        private const val STANDARD_PERCENT = 100
        private const val STANDARD_LABEL = "標準"

        val PERCENTS: List<Int> = listOf(100, 125, 150, 175, 200)
        val ALL: List<TabStripScale> = PERCENTS.map(::TabStripScale)
        val Standard: TabStripScale = ALL.first()
        val LABELS: List<String> = ALL.map { it.label }

        /** A stored or shown value (`150`, `150%`, `標準`); anything else, a value from a newer version included, is standard. */
        fun of(value: String?): TabStripScale {
            val percent = value?.trim()?.removeSuffix("%")?.toIntOrNull() ?: return Standard
            return ALL.firstOrNull { it.percent == percent } ?: Standard
        }
    }
}

/**
 * Draws [content] (a tab strip or a tab, laid out in dp and sp for the standard size) at [scale]: every dp and sp grows by
 * the same factor. [systemFontScale] is the strip's own earlier choice and has no default: futacha's and toshiaki's cell
 * left the system font size out (its labels must stay inside their band), ftutter's and futaber's followed it. At the
 * standard size the density is the screen's own, so nothing moves.
 */
@Composable
fun ScaledTabCell(scale: TabStripScale, systemFontScale: Boolean, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val fontScale = if (systemFontScale) density.fontScale else 1f
    CompositionLocalProvider(LocalDensity provides Density(density.density * scale.factor, fontScale), content = content)
}
