package com.valoser.futacha.shared.ui.board


import androidx.compose.runtime.Composable
import android.view.View
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import java.util.WeakHashMap

/**
 * The OS keeps one "screen on" flag, so overlapping effects share it: the flag goes on with the first
 * holder and off only when the last one lets go, in whatever order they are disposed. Used on the main thread.
 */
internal class KeepScreenOnCounter(private val apply: (Boolean) -> Unit) {
    var holders: Int = 0
        private set

    fun acquire() {
        holders += 1
        if (holders == 1) apply(true)
    }

    fun release() {
        if (holders == 0) return
        holders -= 1
        if (holders == 0) apply(false)
    }
}

/** One counter per window's view (the flag belongs to the view); touched on the main thread only. */
private val androidKeepScreenOn = WeakHashMap<View, KeepScreenOnCounter>()

/** Keeps the display awake while [enabled] (reference app 18-20: the screen stays on while a video plays). */
@Composable
internal fun PlatformKeepScreenOnEffect(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        val counter = androidKeepScreenOn.getOrPut(view) { KeepScreenOnCounter { on -> view.keepScreenOn = on } }
        counter.acquire()
        onDispose {
            counter.release()
            if (counter.holders == 0) androidKeepScreenOn.remove(view)
        }
    }
}
