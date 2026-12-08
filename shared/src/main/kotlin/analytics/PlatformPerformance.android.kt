package com.valoser.futacha.shared.analytics

import android.content.Context
import com.google.firebase.perf.FirebasePerformance

// Gemini 12-07 Low: set on the IO thread, read from any.
@Volatile private var performance: FirebasePerformance? = null

object PlatformPerformance {
    fun configure(platformContext: Context?) {
        val context = platformContext ?: return
        ensureFirebaseInitialized(context) ?: return
        performance = FirebasePerformance.getInstance()
    }

    fun setPerformanceCollectionEnabled(enabled: Boolean) {
        performance?.isPerformanceCollectionEnabled = enabled
    }
}
