package com.valoser.futacha.shared.ui.futaber

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * Android: the navigation bar at the bottom takes the mode's bar colour and its glyphs follow that colour, which can
 * differ from the status bar's (ふたば: a red top, a white bottom bar). Called after [com.valoser.futacha.shared.ui.theme.ApplyFutachaSystemBars],
 * whose navigation-bar settings it overrides; the shared function and the other modes are left as they are..
 */
@Composable
@Suppress("DEPRECATION")
internal fun ApplyFutaberNavigationBar(color: Color, darkIcons: Boolean, statusColor: Color) {
    val view = LocalView.current
    SideEffect {
        val window = view.context.findFutaberActivity()?.window ?: return@SideEffect
        window.navigationBarColor = color.toArgb()
        WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = darkIcons
    }
}

private tailrec fun Context.findFutaberActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findFutaberActivity()
    else -> null
}
