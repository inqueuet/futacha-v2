package com.valoser.futacha.shared.analytics

import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.describeFailureForLog

private const val PERFORMANCE_TAG = "PerformanceTracker"

/**
 * Owner decision 2026-12-08: Performance collects in every mode and there is no switch. futacha records no custom
 * traces; only Performance's automatic collection (app start, screen rendering, network requests) is sent.
 */
object PerformanceTracker {
    fun configure(platformContext: android.content.Context?) {
        runAnalyticsSdkCatching {
            PlatformPerformance.configure(platformContext)
            PlatformPerformance.setPerformanceCollectionEnabled(true)
        }.onFailure {
            Logger.w(PERFORMANCE_TAG, "Failed to configure performance monitoring: ${describeFailureForLog(it)}")
        }
    }
}
