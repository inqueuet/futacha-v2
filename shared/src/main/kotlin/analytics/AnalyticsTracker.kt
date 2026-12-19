package com.valoser.futacha.shared.analytics

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.network.describeFailureForLog
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.MutableStateFlow

private const val TAG = "AnalyticsTracker"
private const val MAX_ANALYTICS_SOURCE_CHARS = 8 * 1024

/**
 * Owner decision 2026-12-08: the app sends no custom Analytics events (no screen_view, screen_transition, ui_gesture,
 * ui_control_action or essential_app_active) and has no 「匿名の品質改善データ」 switch. This only starts the
 * Firebase SDK with collection on, so Firebase's automatic events are kept, in every mode.
 */
object AnalyticsTracker {
    private val isConfigured = MutableStateFlow(false)

    fun configure(platformContext: android.content.Context?) {
        runAnalyticsSdkCatching {
            // Audit 68: a configure that set nothing up is not "configured".
            if (!PlatformAnalytics.configure(platformContext)) {
                Logger.w(TAG, "Analytics is not available on this build")
                return@runAnalyticsSdkCatching
            }
            isConfigured.value = true
            PlatformAnalytics.setAnalyticsCollectionEnabled(true)
        }.onFailure {
            Logger.w(TAG, "Failed to configure analytics: ${describeFailureForLog(it)}")
        }
    }

    /** Gemini 12-07 r2 R2-M11: whether [configure] set up the SDK (it keeps its own failures to itself). */
    fun isConfigured(): Boolean = isConfigured.value
}

/*
 * The helpers below turn board URLs and errors into coarse labels (kinds, categories) for Crashlytics keys and logs,
 * so no user-provided string is exported.
 */
fun analyticsBoardKind(boardUrl: String): String {
    return if (boardUrl.contains("example.com", ignoreCase = true)) "mock" else "remote"
}

fun analyticsFailureCategory(error: Throwable): String {
    val type = error::class.simpleName.orEmpty().cutText(256).lowercase()
    val message = error.message.orEmpty().cutText(MAX_ANALYTICS_SOURCE_CHARS).lowercase()
    return when {
        "timeout" in type || "timeout" in message -> "timeout"
        "cancel" in type || "cancel" in message -> "cancelled"
        "404" in message -> "http_404"
        "410" in message -> "http_410"
        Regex("""(?<![A-Za-z0-9_])5\p{Nd}\p{Nd}(?![A-Za-z0-9_])""").containsMatchIn(message) -> "http_5xx"
        "too large" in message || "content-length" in message -> "body_too_large"
        "parse" in type || "parse" in message || "parser" in message -> "parse_failed"
        "dns" in message || "resolve" in message || "host" in message -> "dns_error"
        "network" in type || "network" in message || "http" in message -> "network_error"
        else -> "unknown"
    }
}
