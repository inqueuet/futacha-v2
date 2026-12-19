package com.valoser.futacha.shared.classic

/** Reads the stable key first and then any pre-migration Japanese-title keys. */
internal fun Map<String, String>.classicPreferenceValue(
    path: String,
    preferenceKey: String,
    vararg legacyTitles: String
): String? {
    // The thread cache limit is read through the one list the size control reads too: the two never show and enforce
    // different values.
    if (preferenceKey == COMMON_THREAD_CACHE_KEY) return THREAD_CACHE_LIMIT_KEYS.firstNotNullOfOrNull { this[it] }
    this[classicPreferenceStorageKey(path, preferenceKey)]?.let { return it }
    if (preferenceKey == COMMON_PRIVACY_ALPHA_KEY) {
        this["compat.catalog.プライバシー透明度"]?.let { return it }
        this["compat.thread.プライバシー透明度"]?.let { return it }
    }
    legacyTitles.forEach { title ->
        this["compat.$path.$title"]?.let { return it }
    }
    return null
}

internal const val COMMON_PRIVACY_ALPHA_KEY = "commonPrivacyAlpha"

internal const val COMMON_THREAD_CACHE_KEY = "commonThreadCache"

internal const val COMMON_THREAD_CACHE_STABLE_STORAGE_KEY = "compat.storage.commonThreadCache"

/**
 * The keys of the thread cache limit, in the order both the settings screen ([classicPreferenceValue]) and the size
 * control read them: the enforced (reference app-compatible Japanese) key, then the stable English key of the first
 * compatibility build. The size control read only the first, so a limit kept under the second (an old app's backup
 * restored before) was shown and not enforced. Writes use the first.
 */
internal val THREAD_CACHE_LIMIT_KEYS = listOf(CLASSIC_THREAD_CACHE_PREFERENCE_KEY, COMMON_THREAD_CACHE_STABLE_STORAGE_KEY)

/**
 * Compatibility preferences use the original reference app preference keys, namespaced away from the
 * modern Futacha settings. commonPrivacyAlpha is deliberately shared by Catalog and Thread,
 * matching the reference app's single preference key.
 */
internal fun classicPreferenceStorageKey(path: String, preferenceKey: String): String =
    when (preferenceKey) {
        COMMON_PRIVACY_ALPHA_KEY -> COMMON_PRIVACY_ALPHA_STORAGE_KEY
        COMMON_THREAD_CACHE_KEY -> CLASSIC_THREAD_CACHE_PREFERENCE_KEY
        else -> "compat.$path.$preferenceKey"
    }

internal const val COMMON_PRIVACY_ALPHA_STORAGE_KEY = "compat.common.commonPrivacyAlpha"
