package com.valoser.futacha.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal const val ADMINISTRATOR_WRITING_LABEL = "管理人の書き込み"

/** The mark over a post the site's administrator wrote (`isAdministratorWriting`), the same in all 4 modes and on any background. */
@Composable
internal fun AdministratorWritingLabel(modifier: Modifier = Modifier) {
    Text(
        ADMINISTRATOR_WRITING_LABEL,
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .background(Color(0xFFB71C1C), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .testTag("administrator-writing-label")
    )
}
