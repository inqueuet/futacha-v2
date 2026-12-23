package com.valoser.futacha.shared.ui.image

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.media.MediaFeature
import com.valoser.futacha.shared.media.MediaFeatureGate
import com.valoser.futacha.shared.media.MediaFeatureSettings
import com.valoser.futacha.shared.media.MediaFeatureSwitch

/**
 * What the screen draws by. Until the stored settings are read it is a stand-in ("all off"): nothing is given up for it.
 * A decision that ends or removes something asks [rememberMediaFeatureSwitch], which every mode's gate answers.
 */
val LocalMediaFeatureSettings = staticCompositionLocalOf { MediaFeatureSettings.Disabled }
val LocalMediaFeatureGate = staticCompositionLocalOf<MediaFeatureGate?> { null }
val LocalPromptContentVisible = staticCompositionLocalOf { true }
val LocalMediaFeatureUpdater = staticCompositionLocalOf<(suspend ((MediaFeatureSettings) -> MediaFeatureSettings) -> Unit)?> { null }

/** Whether [feature] is on, off or not read yet, as the gate holds it (a permit is given exactly while it is on). */
@Composable
internal fun rememberMediaFeatureSwitch(feature: MediaFeature): MediaFeatureSwitch {
    val gate = LocalMediaFeatureGate.current ?: return MediaFeatureSwitch.NOT_READ
    val switches = remember(gate, feature) { gate.switches(feature) }
    val now by switches.collectAsStateWithLifecycle(gate.switchOf(feature))
    return now
}
