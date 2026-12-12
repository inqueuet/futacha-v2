package com.valoser.futacha.shared.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiForegroundLifecycleEffect

/** The Android host supplies edge information unavailable to ordinary BackHandler. */
@Composable
internal fun ThreadDrawerBackGestureHandler(enabled: Boolean, onOpenDrawer: () -> Unit) {
    val owner = remember { Any() }
    val bus = com.valoser.futacha.shared.mode.backGestureBus()
    var foreground by remember { mutableStateOf(false) }
    ToshiakiForegroundLifecycleEffect { visible ->
        // Invalidate a captured gesture immediately on Activity pause; don't
        // leave a background thread registered until the next recomposition.
        if (!visible) bus.unregister(owner)
        foreground = visible
    }
    val latestEnabled = rememberUpdatedState(enabled && foreground)
    val latestOpenDrawer = rememberUpdatedState(onOpenDrawer)
    DisposableEffect(owner, enabled, foreground) {
        if (enabled && foreground) {
            bus.register(owner) {
                if (latestEnabled.value) {
                    latestOpenDrawer.value()
                    true
                } else false
            }
        }
        onDispose { bus.unregister(owner) }
    }
}
