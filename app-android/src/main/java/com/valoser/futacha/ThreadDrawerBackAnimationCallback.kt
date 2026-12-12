package com.valoser.futacha

import android.os.Build
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import androidx.annotation.RequiresApi
import com.valoser.futacha.shared.mode.BackGestureBus

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal class ThreadDrawerBackAnimationCallback(
    private val bus: BackGestureBus,
    private val onBack: () -> Unit,
) : OnBackAnimationCallback {
    private var drawerRequest: (() -> Boolean)? = null

    override fun onBackStarted(backEvent: BackEvent) {
        // ViewRootImpl also sends onBackStarted for button Back. Android 14/15
        // use EDGE_LEFT with (0, 0), while newer versions can use EDGE_NONE or
        // NaN coordinates. Only a real touch position may open the drawer.
        val hasTouchPosition = backEvent.touchX.isFinite() && backEvent.touchY.isFinite() &&
            (backEvent.touchX != 0f || backEvent.touchY != 0f)
        drawerRequest = if (backEvent.swipeEdge == BackEvent.EDGE_LEFT && hasTouchPosition) {
            bus.captureDrawerRequest()
        } else null
    }

    override fun onBackProgressed(backEvent: BackEvent) = Unit

    override fun onBackCancelled() {
        drawerRequest = null
    }

    override fun onBackInvoked() {
        // Android limits exclusion to 200dp. Outside that region a thread's
        // left-edge swipe reaches this callback instead of Compose's drawer.
        val request = drawerRequest
        drawerRequest = null
        if (request != null) {
            // A screen disposed or blocked during the gesture rejects the
            // captured request. Drop it rather than navigating its successor.
            val _ = request()
        } else {
            onBack()
        }
    }
}

/**
 * Whether the Activity hooks Back with [ThreadDrawerBackAnimationCallback]: always in the other modes, as before; in
 * ふたちゃ only while a thread is registered (owner 2026-12-09: standard components).
 */
internal fun isCompatBackAnimationCallbackWanted(
    profile: com.valoser.futacha.shared.mode.ExperienceProfile,
    threadRegistered: Boolean
): Boolean = profile != com.valoser.futacha.shared.mode.ExperienceProfile.FUTACHA || threadRegistered
