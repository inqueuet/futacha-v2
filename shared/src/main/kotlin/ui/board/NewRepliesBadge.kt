package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

@Composable
internal fun CatalogNewRepliesBadge(count: Int, modifier: Modifier = Modifier, compact: Boolean = false) {
    if (count <= 0) return
    Surface(modifier = modifier.semantics { contentDescription = "新着レス${count}件" },
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shape = RoundedCornerShape(4.dp)) {
        Text(if (compact) "+$count" else "新着 $count", fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelSmall, maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
    }
}
