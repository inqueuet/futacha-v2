package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.CatalogFetchSettings
/**
 * The single mapping from the shared "スレッド数" preference to catalog fetch
 * settings. Every caller (both modes and the watcher) must use it: different
 * settings per caller make the repository re-post catset on every switch.
 * Returns null when the preference is unset.
 */
internal fun classicCatalogFetchSettingsFromPreferences(preferences: Map<String, String>): CatalogFetchSettings? =
    preferences.classicPreferenceValue("catalog", "catalogThreadSize", "スレッド数")
        ?.filter(Char::isDigit)?.toIntOrNull()
        ?.let(::classicCatalogFetchSettings)

/**
 * The reference app sends catalogThreadSize as `${size / 25}x25x256x0x1`.
 * The reference app uses integer division here, not a ceiling. Keep the
 * exact wire value so the selected size is not silently changed by a mode
 * switch or background refresh (#17).
 */
internal fun classicCatalogFetchSettings(threadCount: Int): CatalogFetchSettings {
    val normalizedCount = threadCount.coerceIn(50, 3_000)
    val columns = (normalizedCount / 25).coerceIn(2, 120)
    return CatalogFetchSettings(
        columns = columns,
        rows = 25,
        titleLines = 256,
        showVisitedHistory = true
    ).normalized()
}
