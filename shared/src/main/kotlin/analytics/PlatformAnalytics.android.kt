package com.valoser.futacha.shared.analytics

import android.content.Context
import com.google.firebase.analytics.FirebaseAnalytics

object PlatformAnalytics {
    // Gemini 12-07 Low: set on the IO thread, read from any.
    @Volatile private var analytics: FirebaseAnalytics? = null

    /** True once Firebase Analytics is set up; false when there is no context or Firebase could not start. */
    fun configure(platformContext: Context?): Boolean {
        val context = platformContext ?: return false
        ensureFirebaseInitialized(context) ?: return false
        analytics = FirebaseAnalytics.getInstance(context.applicationContext)
        return true
    }

    fun setAnalyticsCollectionEnabled(enabled: Boolean) {
        analytics?.setAnalyticsCollectionEnabled(enabled)
    }
}
