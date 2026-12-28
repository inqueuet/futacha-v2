package com.valoser.futacha.shared.ui

import androidx.compose.ui.unit.Dp

/** 「画像の大きさ」 of the catalog's list view, one choice for futacha and toshiaki. Standard is each mode's earlier size. */
enum class CatalogListPictureScale(private val percent: Int, val label: String) {
    STANDARD(100, "標準"), P125(125, "125%"), P150(150, "150%"), P200(200, "200%");

    val stored: String get() = percent.toString()

    /** [base] made larger, but never past 40% of a list [width] wide: the title stays readable beside it. */
    fun sizeOf(base: Dp, width: Dp): Dp = if (this == STANDARD) base else (base * (percent / 100f)).coerceAtMost(maxOf(base, width * 0.4f))

    companion object {
        const val KEY = "catalogListPictureScale"
        val LABELS: List<String> = entries.map { it.label }

        /** A stored or shown value; anything else, a value from a newer version included, is standard. */
        fun of(value: String?): CatalogListPictureScale {
            val text = value?.trim() ?: return STANDARD
            return entries.firstOrNull { it.stored == text || it.label == text } ?: STANDARD
        }
    }
}
