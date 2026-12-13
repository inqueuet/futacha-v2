package com.valoser.futacha.shared.analytics

import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.describeFailureForLog

private const val CRASH_REPORTER_TAG = "CrashReporter"
private const val MAX_KEY_LENGTH = 40
private const val MAX_VALUE_LENGTH = 100
private const val MAX_LOG_LENGTH = 300
private const val MAX_CRASH_SOURCE_CHARS = 8 * 1024
private const val MAX_NON_FATAL_KEYS = 16

object CrashReporter {
    // Owner decision 2026-12-08: Crashlytics collects in every mode; there is no switch.
    fun configure(platformContext: android.content.Context?) {
        runAnalyticsSdkCatching {
            PlatformCrashReporter.configure(platformContext)
            PlatformCrashReporter.setCrashlyticsCollectionEnabled(true)
        }.onFailure {
            Logger.w(CRASH_REPORTER_TAG, "Failed to configure crash reporting: ${describeFailureForLog(it)}")
        }
    }

    fun setKey(name: String, value: String) {
        val key = sanitizeCrashKey(name)
        val sanitizedValue = sanitizeCrashValue(value)
        if (sanitizedValue.isBlank()) return
        runAnalyticsSdkCatching {
            PlatformCrashReporter.setCustomKey(key, sanitizedValue)
        }.onFailure {
            Logger.w(CRASH_REPORTER_TAG, "Failed to set crash key $key: ${describeFailureForLog(it)}")
        }
    }

    fun log(message: String) {
        val sanitized = message.take(MAX_CRASH_SOURCE_CHARS).trim().take(MAX_LOG_LENGTH)
        if (sanitized.isBlank()) return
        // A crash log line that cannot be written has nowhere else to go.
        val _ = runAnalyticsSdkCatching {
            PlatformCrashReporter.log(sanitized)
        }
    }

    fun recordNonFatal(
        error: Throwable,
        keys: Map<String, String> = emptyMap()
    ) {
        keys.asSequence().take(MAX_NON_FATAL_KEYS).forEach { (key, value) -> setKey(key, value) }
        runAnalyticsSdkCatching {
            PlatformCrashReporter.recordException(
                error = error,
                sanitizedMessage = buildSanitizedCrashExceptionMessage(error)
            )
        }.onFailure {
            Logger.w(CRASH_REPORTER_TAG, "Failed to record non-fatal exception: ${describeFailureForLog(it)}")
        }
    }
}


internal fun buildSanitizedCrashExceptionMessage(error: Throwable): String {
    val type = error::class.simpleName
        ?.take(96)
        ?.takeIf { it.isNotBlank() }
        ?: "Throwable"
    return "type=$type category=${analyticsFailureCategory(error)}"
}

private fun sanitizeCrashKey(raw: String): String {
    val normalized = raw
        .take(MAX_CRASH_SOURCE_CHARS)
        .trim()
        .lowercase()
        .map { char ->
            when {
                char in 'a'..'z' -> char
                char in '0'..'9' -> char
                char == '_' -> char
                else -> '_'
            }
        }
        .joinToString("")
        .replace(Regex("_+"), "_")
        .trim('_')
        .ifBlank { "key" }
    return normalized.take(MAX_KEY_LENGTH).trimEnd('_').ifBlank { "key" }
}

private fun sanitizeCrashValue(raw: String): String {
    return raw
        .take(MAX_CRASH_SOURCE_CHARS)
        .trim()
        .replace(Regex("\\s+"), "_")
        .take(MAX_VALUE_LENGTH)
}
