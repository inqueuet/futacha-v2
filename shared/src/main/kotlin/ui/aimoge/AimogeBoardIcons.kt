package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.classic.AimogeBoardIcons

/** The board's あいもげ icon in a circle; draws nothing (returns false) when the board has none. */
@Composable
fun aimogeBoardIcon(boardUrl: String, size: Dp, modifier: Modifier = Modifier): Boolean {
    val icons by AimogeBoardIcons.icons.collectAsStateWithLifecycle()
    val url = AimogeBoardIcons.iconOf(boardUrl, icons) ?: return false
    AsyncImage(
        model = url,
        imageLoader = LocalFutachaImageLoader.current,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.size(size).clip(CircleShape).testTag("aimoge-board-icon")
    )
    return true
}
