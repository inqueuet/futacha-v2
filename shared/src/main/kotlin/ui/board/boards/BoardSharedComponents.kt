package com.valoser.futacha.shared.ui.board.boards

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

private val SAIDANE_LABEL_TRAILING_COUNT_REGEX = Regex("(\\p{Nd}+)$")

/**
 * Helper function to increment "そうだねx{count}" label
 */
internal fun incrementSaidaneLabel(current: String?): String {
    val normalized = current?.trim().orEmpty()
    val existing = normalized.takeIf { it.isNotBlank() }?.let {
        SAIDANE_LABEL_TRAILING_COUNT_REGEX.find(it)?.value?.toIntOrNull()
    } ?: 0
    val next = (existing + 1).coerceAtLeast(1)
    return "そうだねx$next"
}
