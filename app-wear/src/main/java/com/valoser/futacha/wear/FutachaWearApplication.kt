package com.valoser.futacha.wear

import android.app.Application
import androidx.wear.phone.interactions.notifications.BridgingConfig
import androidx.wear.phone.interactions.notifications.BridgingManager
import com.valoser.futacha.shared.watch.WATCH_ALERT_BRIDGE_TAG
import dagger.hilt.android.HiltAndroidApp

/**
 * The watch's Application, only so Hilt has a container (Phase 10, decision H-4). Nothing is
 * injected yet; the screens, tile and Data Layer service still build their own objects.
 */
@HiltAndroidApp
class FutachaWearApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // A debug build watches the main thread's disk and network use here too (it was the phone's only; see
        // MonitoringArchitectureTest). Only logged, never stops the app.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build()
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedRegistrationObjects().penaltyLog().build()
            )
        }
        // 12-7(b): the watch posts its own watch-word alert, so the phone's copy of it is not bridged here. Other
        // phone notifications (the save progress) still are.
        val _ = runCatching {
            BridgingManager.fromContext(this).setConfig(
                BridgingConfig.Builder(this, true).addExcludedTag(WATCH_ALERT_BRIDGE_TAG).build()
            )
        }
    }
}
