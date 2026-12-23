package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.LocalPlatformContext
import com.valoser.futacha.shared.util.compatUnmeteredNetworkState
import com.valoser.futacha.shared.util.isCompatWifiConnected

/**
 * Whether the line is unmetered, followed while the caller is composed: what a screen decides by it is decided again when
 * the line changes. A screen that asked once ([isCompatWifiConnected]) went on loading as on Wi-Fi after the change to a
 * metered line, until something else drew it again (UnmeteredNetworkArchitectureTest keeps it out of the screens).
 */
@Composable
internal fun rememberUnmeteredNetwork(): Boolean {
    val context = LocalPlatformContext.current
    val state = remember(context) { compatUnmeteredNetworkState(context) }
    // The system refused the listener: asked anew at each composition.
    return state?.collectAsStateWithLifecycle()?.value ?: isCompatWifiConnected(context)
}
