package com.valoser.futacha.shared.classic

/** Reads the stable key first and then any pre-migration Japanese-title keys. */
internal fun Map<String, String>.classicPreferenceValue(
    path: String,
    preferenceKey: String,
    vararg legacyTitles: String
): String? {
    this[classicPreferenceStorageKey(path, preferenceKey)]?.let { return it }
    if (preferenceKey == COMMON_PRIVACY_ALPHA_KEY) {
        this["compat.catalog.プライバシー透明度"]?.let { return it }
        this["compat.thread.プライバシー透明度"]?.let { return it }
    }
    if (preferenceKey == COMMON_THREAD_CACHE_KEY) {
        // The first compatibility build used the stable English key.  The
        // Android quota enforcer uses the reference app-compatible Japanese key, so
        // read both while writes use the enforced key above.
        this[COMMON_THREAD_CACHE_STABLE_STORAGE_KEY]?.let { return it }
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
