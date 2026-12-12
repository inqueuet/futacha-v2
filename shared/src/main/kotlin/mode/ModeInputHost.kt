package com.valoser.futacha.shared.mode

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
/**
 * Phase 14 11-D8: the Activity that hosts the screens owns their volume-key and Back-gesture buses (they were
 * process-wide objects). The screens find them through the composition's Activity.
 */
interface ModeInputHost {
    val modeVolumeKeys: VolumeKeyBus
    val modeBackGestures: BackGestureBus
}

/** Screens shown without a [ModeInputHost] (a test's plain Activity) share these; nothing dispatches to them. */
@PublishedApi internal val unhostedVolumeKeys = VolumeKeyBus()
@PublishedApi internal val unhostedBackGestures = BackGestureBus()

// Inline: a function of its own was one more composition group on every screen that reads its bus (toshiaki's
// recomposition baseline, catalog 229 -> 243, back 254 -> 269); inline reads the Activity in the caller's group.

/** The volume-key bus of the Activity this composition runs in. */
@Composable
@Suppress("NOTHING_TO_INLINE")
inline fun volumeKeyBus(): VolumeKeyBus =
    (LocalActivity.current as? ModeInputHost)?.modeVolumeKeys ?: unhostedVolumeKeys

/** The Back-gesture bus of the Activity this composition runs in. */
@Composable
@Suppress("NOTHING_TO_INLINE")
inline fun backGestureBus(): BackGestureBus =
    (LocalActivity.current as? ModeInputHost)?.modeBackGestures ?: unhostedBackGestures
