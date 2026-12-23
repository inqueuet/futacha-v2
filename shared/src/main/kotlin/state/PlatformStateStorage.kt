package com.valoser.futacha.shared.state

import kotlinx.coroutines.flow.Flow
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import com.valoser.futacha.shared.util.DEFAULT_MANUAL_SAVE_ROOT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

// Where the app state is kept on the device: the interface the store reads and writes through, and its DataStore implementation. Split out of AppStateStore.kt.

@MustUseReturnValues
internal interface PlatformStateStorage {
    val mediaFeatureSettingsJson: Flow<String?>
    val boardsJson: Flow<String?>
    val historyJson: Flow<String?>
    val privacyFilterEnabled: Flow<Boolean>
    val backgroundRefreshEnabled: Flow<Boolean>
    val updateCheckEnabled: Flow<Boolean>
    val watchAlertEnabled: Flow<Boolean>
    val hasShownPostingNotice: Flow<Boolean>
    val pastThreadSearchNoticeHidden: Flow<Boolean>
    val lightweightModeEnabled: Flow<Boolean>
    val threadSummaryModeEnabled: Flow<Boolean>
    val aiPostFilterEnabled: Flow<Boolean>
    val aiCommandEnabled: Flow<Boolean>
    val appLockPasswordHash: Flow<String?>
    val manualSaveDirectory: Flow<String>
    val attachmentPickerPreference: Flow<String?>
    val saveDirectorySelection: Flow<String?>
    val threadGalleryTapAction: Flow<String?>
    val threadGalleryThumbnailMode: Flow<String?>
    val themeMode: Flow<String?>
    val themePalette: Flow<String?>
    val appIconVariant: Flow<String?>
    val threadDisplayMode: Flow<String?>
    val threadBodyTextSize: Flow<String?>
    val threadPostImageSize: Flow<String?>
    val compactThreadHeaderEnabled: Flow<Boolean>
    val lastUsedDeleteKey: Flow<String?>
    val catalogModeMapJson: Flow<String?>
    val catalogDisplayStyle: Flow<String?>
    val catalogGridColumns: Flow<String?>
    val catalogFetchRows: Flow<String?>
    val ngHeadersJson: Flow<String?>
    val ngWordsJson: Flow<String?>
    val catalogNgWordsJson: Flow<String?>
    val watchWordsJson: Flow<String?>
    val boardWatchWordsJson: Flow<String?>
    val selfPostIdentifiersJson: Flow<String?>
    val preferredFileManagerPackage: Flow<String>
    val preferredFileManagerLabel: Flow<String>
    val threadMenuConfigJson: Flow<String?>
    val threadSettingsMenuConfigJson: Flow<String?>
    val threadMenuEntriesConfigJson: Flow<String?>
    val catalogNavEntriesConfigJson: Flow<String?>

    suspend fun updateMediaFeatureSettingsJson(value: String)
    suspend fun updateBoardsJson(value: String)

    /**
     * 12-S6 (design §5-5, S6R-C4): takes `boards_json` away (a restored copy that had no key). Today only
     * [updateBoardsJson] existed; without the key, `seedFrom` and `seedIfEmpty` treat the device as new again.
     */
    suspend fun clearBoardsJson()

    /**
     * Writes [replacement] over the stored board list [unreadable], which does not decode, keeping [unreadable] beside it
     * in the same write ([unreadableBoardsAsideKeys]). False, with nothing written, when another list is stored by now or
     * every place to keep one holds another value: a list of the person's is never written over with no copy left.
     */
    suspend fun replaceUnreadableBoardsJson(unreadable: String, replacement: String): Boolean
    suspend fun updateHistoryJson(value: String)
    suspend fun updatePrivacyFilterEnabled(enabled: Boolean)
    suspend fun updateBackgroundRefreshEnabled(enabled: Boolean)
    suspend fun updateUpdateCheckEnabled(enabled: Boolean)
    suspend fun updateWatchAlertEnabled(enabled: Boolean)
    suspend fun updateHasShownPostingNotice(shown: Boolean)
    suspend fun updatePastThreadSearchNoticeHidden(hidden: Boolean)
    suspend fun updateLightweightModeEnabled(enabled: Boolean)
    suspend fun updateThreadSummaryModeEnabled(enabled: Boolean)
    suspend fun updateAiPostFilterEnabled(enabled: Boolean)
    suspend fun updateAiCommandEnabled(enabled: Boolean)
    suspend fun updateAppLockPasswordHash(value: String)
    suspend fun updateAppLockBiometricEnabled(enabled: Boolean)
    /** Writes [replacement] only while the stored hash is still [expected]. Returns whether it wrote. */
    suspend fun replaceAppLockPasswordHashIfUnchanged(expected: String, replacement: String): Boolean
    suspend fun updateManualSaveDirectory(directory: String)
    suspend fun updateAttachmentPickerPreference(preference: String)
    suspend fun updateSaveDirectorySelection(selection: String)
    suspend fun updateThreadGalleryTapAction(action: String)
    suspend fun updateThreadGalleryThumbnailMode(mode: String)
    suspend fun updateThemeMode(mode: String)
    suspend fun updateThemePalette(palette: String)
    suspend fun updateAppIconVariant(variant: String)
    suspend fun updateThreadDisplayMode(mode: String)
    suspend fun updateThreadBodyTextSize(size: String)
    suspend fun updateThreadPostImageSize(size: String)
    suspend fun updateCompactThreadHeaderEnabled(enabled: Boolean)
    suspend fun updateLastUsedDeleteKey(value: String)
    suspend fun updateCatalogModeMapJson(value: String)
    suspend fun updateCatalogDisplayStyle(style: String)
    suspend fun updateCatalogGridColumns(columns: String)
    suspend fun updateCatalogFetchRows(rows: String)
    suspend fun updateNgHeadersJson(value: String)
    suspend fun updateNgWordsJson(value: String)
    suspend fun updateCatalogNgWordsJson(value: String)
    suspend fun updateWatchWordsJson(value: String)
    suspend fun updateBoardWatchWordsJson(value: String)
    suspend fun updateSelfPostIdentifiersJson(value: String)
    suspend fun updatePreferredFileManager(packageName: String, label: String)
    suspend fun updatePreferredFileManagerPackage(packageName: String)
    suspend fun updatePreferredFileManagerLabel(label: String)
    suspend fun updateThreadMenuConfigJson(value: String)
    suspend fun updateThreadSettingsMenuConfigJson(value: String)
    suspend fun updateThreadMenuEntriesConfigJson(value: String)
    suspend fun updateCatalogNavEntriesConfigJson(value: String)

    suspend fun seedIfEmpty(seedBundles: AppStateSeedBundles)
}

private const val DATASTORE_NAME = "futacha_state"
private const val MAX_DATASTORE_READ_RETRIES = 5L
/** Where a stored board list that did not decode is kept, the first free one taken; four different ones at most. */
internal fun unreadableBoardsAsideKeys(boardsKey: String): List<String> =
    listOf("$boardsKey.unreadable") + (2..4).map { "$boardsKey.unreadable.$it" }

/** Set before the first DataStore read so the corruption handler can find the damaged file. */
private val dataStoreRecoveryContext = AtomicReference<Context?>(null)
private val Context.dataStore by preferencesDataStore(
    name = DATASTORE_NAME,
    // Keeps every readable entry (boards, NG, app-lock password ...) and a copy
    // of the damaged file instead of silently resetting everything (G-19).
    // The handler runs on DataStore's IO scope, so resolving the path there is safe.
    corruptionHandler = recoveringPreferencesCorruptionHandler(
        settingsFile = { dataStoreRecoveryContext.get()?.preferencesDataStoreFile(DATASTORE_NAME) }
    )
)

internal fun createPlatformStateStorage(platformContext: Context? = null): PlatformStateStorage {
    val context = platformContext?.applicationContext
        ?: throw IllegalArgumentException("Android Context is required to create AppStateStore")
    return AndroidPlatformStateStorage(context)
}

/**
 * Where the preference writes start, one at a time and in the order they were asked for: DataStore writes its edits in
 * the order `edit` is called, but on [Dispatchers.IO] two writes asked for one after the other (a delete key typed
 * letter by letter) could call it in either order, and the older value could be the one stored.
 */
private val dataStoreWrites = Dispatchers.IO.limitedParallelism(1, "app-state-writes")

private class AndroidPlatformStateStorage(
    context: Context
) : PlatformStateStorage {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    init {
        dataStoreRecoveryContext.compareAndSet(null, context)
    }
    private val pendingRecoveryNoticeChecked = AtomicBoolean(false)

    private val mediaFeatureSettingsKey = stringPreferencesKey(com.valoser.futacha.shared.media.MEDIA_FEATURE_SETTINGS_KEY)
    private val boardsKey = stringPreferencesKey("boards_json")
    private val historyKey = stringPreferencesKey("history_json")
    private val privacyFilterKey = booleanPreferencesKey("privacy_filter_enabled")
    private val backgroundRefreshKey = booleanPreferencesKey("background_refresh_enabled")
    private val updateCheckKey = booleanPreferencesKey("update_check_enabled")
    private val watchAlertKey = booleanPreferencesKey("watch_alert_enabled")
    private val postingNoticeKey = booleanPreferencesKey("has_shown_posting_notice")
    private val pastThreadSearchNoticeHiddenKey = booleanPreferencesKey("past_thread_search_notice_hidden")
    private val lightweightModeKey = booleanPreferencesKey("lightweight_mode_enabled")
    private val threadSummaryModeKey = booleanPreferencesKey("thread_summary_mode_enabled")
    private val aiPostFilterKey = booleanPreferencesKey("ai_post_filter_enabled")
    private val aiCommandKey = booleanPreferencesKey("ai_command_enabled")
    // Owner decision 2026-12-08: 「匿名の品質改善データ」 is gone. Old prefs and backups may still hold
    // "telemetry_collection_enabled"; nothing reads it, so it is ignored.
    private val appLockBiometricEnabledKey = booleanPreferencesKey(APP_LOCK_BIOMETRIC_ENABLED_PREFERENCE_KEY)
    private val appLockPasswordHashKey = stringPreferencesKey("app_lock_password_hash")
    private val displayStyleKey = stringPreferencesKey("catalog_display_style")
    private val gridColumnsKey = stringPreferencesKey("catalog_grid_columns")
    private val catalogFetchRowsKey = stringPreferencesKey("catalog_fetch_rows")
    private val manualSaveDirectoryKey = stringPreferencesKey("manual_save_directory")
    private val attachmentPickerPreferenceKey = stringPreferencesKey("attachment_picker_preference")
    private val saveDirectorySelectionKey = stringPreferencesKey("save_directory_selection")
    private val threadGalleryTapActionKey = stringPreferencesKey("thread_gallery_tap_action")
    private val threadGalleryThumbnailModeKey = stringPreferencesKey("thread_gallery_thumbnail_mode")
    private val themeModeKey = stringPreferencesKey("theme_mode")
    private val themePaletteKey = stringPreferencesKey("theme_palette")
    private val appIconVariantKey = stringPreferencesKey("app_icon_variant")
    private val threadDisplayModeKey = stringPreferencesKey("thread_display_mode")
    private val threadBodyTextSizeKey = stringPreferencesKey("thread_body_text_size")
    private val threadPostImageSizeKey = stringPreferencesKey("thread_post_image_size")
    private val compactThreadHeaderEnabledKey = booleanPreferencesKey("compact_thread_header_enabled")
    private val catalogModeMapKey = stringPreferencesKey("catalog_mode_map_json")
    private val ngHeadersKey = stringPreferencesKey("ng_headers_json")
    private val ngWordsKey = stringPreferencesKey("ng_words_json")
    private val catalogNgWordsKey = stringPreferencesKey("catalog_ng_words_json")
    private val watchWordsKey = stringPreferencesKey("watch_words_json")
    private val boardWatchWordsKey = stringPreferencesKey("board_watch_words_json")
    private val selfPostIdentifiersKey = stringPreferencesKey("self_post_identifiers_json")
    private val threadMenuConfigKey = stringPreferencesKey("thread_menu_config_json")
    private val threadMenuEntriesKey = stringPreferencesKey("thread_menu_entries_json")
    private val catalogNavEntriesKey = stringPreferencesKey("catalog_nav_entries_json")
    private val preferredFileManagerPackageKey = stringPreferencesKey("preferred_file_manager_package")
    private val preferredFileManagerLabelKey = stringPreferencesKey("preferred_file_manager_label")
    private val threadSettingsMenuConfigKey = stringPreferencesKey("thread_settings_menu_config_json")
    private val lastUsedDeleteKeyPreferencesKey = stringPreferencesKey("last_used_delete_key")
    /** Each collection keeps what it showed while reads fail, and a one-shot read gets only a value read now (StoredReadRetry.kt). */
    private val safeData: Flow<Preferences> =
        context.dataStore.data
            .onStart {
                if (pendingRecoveryNoticeChecked.compareAndSet(false, true)) {
                    withContext(Dispatchers.IO) {
                        restorePendingSettingsRecoveryNotice(context.preferencesDataStoreFile(DATASTORE_NAME))
                    }
                }
            }
            .retryingStoredReads(MAX_DATASTORE_READ_RETRIES) { cause ->
                Logger.e("AndroidPlatformStateStorage", "DataStore reads keep failing; still trying", cause)
            }
            .catch { e ->
                if (e is CancellationException) throw e
                throw StorageException("Failed to read DataStore preferences", e)
            }

    override val mediaFeatureSettingsJson: Flow<String?> = safeData.map { it[mediaFeatureSettingsKey] }
    override suspend fun updateMediaFeatureSettingsJson(value: String) {
        updateStringPreference(mediaFeatureSettingsKey, value, "media feature settings", "Failed to save media feature settings")
    }

    override val boardsJson: Flow<String?> =
        safeData.map { prefs -> prefs[boardsKey] }

    override val historyJson: Flow<String?> =
        safeData.map { prefs -> prefs[historyKey] }.distinctUntilChanged()

    override val privacyFilterEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[privacyFilterKey] ?: false }

    override val backgroundRefreshEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[backgroundRefreshKey] ?: false }

    override val updateCheckEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[updateCheckKey] ?: true }

    override val watchAlertEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[watchAlertKey] ?: false }

    override val hasShownPostingNotice: Flow<Boolean> =
        safeData.map { prefs -> prefs[postingNoticeKey] ?: false }

    override val pastThreadSearchNoticeHidden: Flow<Boolean> =
        safeData.map { prefs -> prefs[pastThreadSearchNoticeHiddenKey] ?: false }

    override val lightweightModeEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[lightweightModeKey] ?: false }

    override val threadSummaryModeEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[threadSummaryModeKey] ?: false }

    override val aiPostFilterEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[aiPostFilterKey] ?: false }

    override val aiCommandEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[aiCommandKey] ?: false }

    override val appLockPasswordHash: Flow<String?> =
        safeData.map { prefs -> prefs[appLockPasswordHashKey] }

    override val manualSaveDirectory: Flow<String> =
        safeData.map { prefs -> sanitizeManualSaveDirectoryValue(prefs[manualSaveDirectoryKey]) }

    override val attachmentPickerPreference: Flow<String?> =
        safeData.map { prefs -> prefs[attachmentPickerPreferenceKey] }

    override val saveDirectorySelection: Flow<String?> =
        safeData.map { prefs -> prefs[saveDirectorySelectionKey] }

    override val threadGalleryTapAction: Flow<String?> =
        safeData.map { prefs -> prefs[threadGalleryTapActionKey] }

    override val threadGalleryThumbnailMode: Flow<String?> =
        safeData.map { prefs -> prefs[threadGalleryThumbnailModeKey] }

    override val themeMode: Flow<String?> =
        safeData.map { prefs -> prefs[themeModeKey] }

    override val themePalette: Flow<String?> =
        safeData.map { prefs -> prefs[themePaletteKey] }

    override val appIconVariant: Flow<String?> =
        safeData.map { prefs -> prefs[appIconVariantKey] }

    override val threadDisplayMode: Flow<String?> =
        safeData.map { prefs -> prefs[threadDisplayModeKey] }

    override val threadBodyTextSize: Flow<String?> =
        safeData.map { prefs -> prefs[threadBodyTextSizeKey] }

    override val threadPostImageSize: Flow<String?> =
        safeData.map { prefs -> prefs[threadPostImageSizeKey] }

    override val compactThreadHeaderEnabled: Flow<Boolean> =
        safeData.map { prefs -> prefs[compactThreadHeaderEnabledKey] ?: false }

    override val catalogModeMapJson: Flow<String?> =
        safeData.map { prefs -> prefs[catalogModeMapKey] }

    override val catalogDisplayStyle: Flow<String?> =
        safeData.map { prefs -> prefs[displayStyleKey] }
    override val catalogGridColumns: Flow<String?> =
        safeData.map { prefs -> prefs[gridColumnsKey] }
    override val catalogFetchRows: Flow<String?> =
        safeData.map { prefs -> prefs[catalogFetchRowsKey] }

    override val ngHeadersJson: Flow<String?> =
        safeData.map { prefs -> prefs[ngHeadersKey] }

    override val ngWordsJson: Flow<String?> =
        safeData.map { prefs -> prefs[ngWordsKey] }

    override val catalogNgWordsJson: Flow<String?> =
        safeData.map { prefs -> prefs[catalogNgWordsKey] }

    override val watchWordsJson: Flow<String?> =
        safeData.map { prefs -> prefs[watchWordsKey] }

    override val boardWatchWordsJson: Flow<String?> =
        safeData.map { prefs -> prefs[boardWatchWordsKey] }

    override val selfPostIdentifiersJson: Flow<String?> =
        safeData.map { prefs -> prefs[selfPostIdentifiersKey] }

    override val threadMenuConfigJson: Flow<String?> =
        safeData.map { prefs -> prefs[threadMenuConfigKey] }

    override val threadMenuEntriesConfigJson: Flow<String?> =
        safeData.map { prefs -> prefs[threadMenuEntriesKey] }

    override val catalogNavEntriesConfigJson: Flow<String?> =
        safeData.map { prefs -> prefs[catalogNavEntriesKey] }

    override val threadSettingsMenuConfigJson: Flow<String?> =
        safeData.map { prefs -> prefs[threadSettingsMenuConfigKey] }

    override val preferredFileManagerPackage: Flow<String> =
        safeData.map { prefs -> prefs[preferredFileManagerPackageKey] ?: "" }

    override val preferredFileManagerLabel: Flow<String> =
        safeData.map { prefs -> prefs[preferredFileManagerLabelKey] ?: "" }

    override val lastUsedDeleteKey: Flow<String?> =
        safeData.map { prefs -> prefs[lastUsedDeleteKeyPreferencesKey] }

    private suspend fun updateStringPreference(
        key: Preferences.Key<String>,
        value: String,
        logLabel: String,
        failureMessage: String
    ) {
        try {
            withContext(dataStoreWrites) { context.dataStore.edit { prefs -> prefs[key] = value } }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e("AndroidPlatformStateStorage", "Failed to update $logLabel: ${e.message}")
            throw StorageException(failureMessage, e)
        }
    }

    private suspend fun updateBooleanPreference(
        key: Preferences.Key<Boolean>,
        value: Boolean,
        logLabel: String,
        failureMessage: String
    ) {
        try {
            withContext(dataStoreWrites) { context.dataStore.edit { prefs -> prefs[key] = value } }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e("AndroidPlatformStateStorage", "Failed to update $logLabel: ${e.message}")
            throw StorageException(failureMessage, e)
        }
    }

    private suspend fun updateStringPreferencePair(
        firstKey: Preferences.Key<String>,
        firstValue: String,
        secondKey: Preferences.Key<String>,
        secondValue: String,
        logLabel: String,
        failureMessage: String
    ) {
        try {
            withContext(dataStoreWrites) { context.dataStore.edit { prefs ->
                prefs[firstKey] = firstValue
                prefs[secondKey] = secondValue
            } }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e("AndroidPlatformStateStorage", "Failed to update $logLabel: ${e.message}")
            throw StorageException(failureMessage, e)
        }
    }

    private fun MutablePreferences.seedRequiredStringPreference(
        key: Preferences.Key<String>,
        value: String
    ) {
        if (!contains(key)) {
            this[key] = value
        }
    }

    private fun MutablePreferences.seedRequiredBooleanPreference(
        key: Preferences.Key<Boolean>,
        value: Boolean
    ) {
        if (!contains(key)) {
            this[key] = value
        }
    }

    private fun MutablePreferences.seedOptionalStringPreference(
        key: Preferences.Key<String>,
        value: String?
    ) {
        if (value != null && !contains(key)) {
            this[key] = value
        }
    }

    private fun MutablePreferences.seedFrom(seedBundles: AppStateSeedBundles) {
        seedRequiredStringPreference(boardsKey, seedBundles.boards.boardsJson)
        seedRequiredStringPreference(historyKey, seedBundles.history.historyJson)
        seedRequiredStringPreference(manualSaveDirectoryKey, DEFAULT_MANUAL_SAVE_ROOT)
        seedRequiredBooleanPreference(postingNoticeKey, false)
        seedRequiredBooleanPreference(pastThreadSearchNoticeHiddenKey, false)
        seedOptionalStringPreference(ngHeadersKey, seedBundles.preferences.ngHeadersJson)
        seedOptionalStringPreference(ngWordsKey, seedBundles.preferences.ngWordsJson)
        seedOptionalStringPreference(catalogNgWordsKey, seedBundles.preferences.catalogNgWordsJson)
        seedOptionalStringPreference(watchWordsKey, seedBundles.preferences.watchWordsJson)
        seedOptionalStringPreference(
            selfPostIdentifiersKey,
            seedBundles.preferences.selfPostIdentifiersJson
        )
        seedOptionalStringPreference(catalogModeMapKey, seedBundles.preferences.catalogModeMapJson)
        seedOptionalStringPreference(
            attachmentPickerPreferenceKey,
            seedBundles.preferences.attachmentPickerPreference
        )
        seedOptionalStringPreference(
            saveDirectorySelectionKey,
            seedBundles.preferences.saveDirectorySelection
        )
        seedOptionalStringPreference(
            threadGalleryTapActionKey,
            seedBundles.preferences.threadGalleryTapAction
        )
        seedOptionalStringPreference(
            threadGalleryThumbnailModeKey,
            seedBundles.preferences.threadGalleryThumbnailMode
        )
        seedOptionalStringPreference(themeModeKey, seedBundles.preferences.themeMode)
        seedOptionalStringPreference(themePaletteKey, seedBundles.preferences.themePalette)
        seedOptionalStringPreference(appIconVariantKey, seedBundles.preferences.appIconVariant)
        seedOptionalStringPreference(threadDisplayModeKey, seedBundles.preferences.threadDisplayMode)
        seedOptionalStringPreference(threadBodyTextSizeKey, seedBundles.preferences.threadBodyTextSize)
        seedOptionalStringPreference(threadPostImageSizeKey, seedBundles.preferences.threadPostImageSize)
        seedOptionalStringPreference(
            lastUsedDeleteKeyPreferencesKey,
            seedBundles.preferences.lastUsedDeleteKey
        )
        seedOptionalStringPreference(
            threadMenuConfigKey,
            seedBundles.preferences.threadMenuConfigJson
        )
        seedOptionalStringPreference(
            threadSettingsMenuConfigKey,
            seedBundles.preferences.threadSettingsMenuConfigJson
        )
        seedOptionalStringPreference(
            threadMenuEntriesKey,
            seedBundles.preferences.threadMenuEntriesConfigJson
        )
        seedOptionalStringPreference(
            catalogNavEntriesKey,
            seedBundles.preferences.catalogNavEntriesJson
        )
    }

    override suspend fun updateBoardsJson(value: String) {
        updateStringPreference(boardsKey, value, "boards", "Failed to save boards data")
    }

    override suspend fun clearBoardsJson() {
        try {
            withContext(dataStoreWrites) { context.dataStore.edit { prefs -> prefs.remove(boardsKey) } }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e("AndroidPlatformStateStorage", "Failed to clear boards: ${e.message}")
            throw StorageException("Failed to clear boards data", e)
        }
    }

    override suspend fun replaceUnreadableBoardsJson(unreadable: String, replacement: String): Boolean {
        var replaced = false
        try {
            withContext(dataStoreWrites) { context.dataStore.edit { prefs ->
                replaced = false
                if (prefs[boardsKey] != unreadable) return@edit
                val keys = unreadableBoardsAsideKeys("boards_json").map(::stringPreferencesKey)
                if (keys.none { prefs[it] == unreadable }) prefs[keys.firstOrNull { prefs[it] == null } ?: return@edit] = unreadable
                prefs[boardsKey] = replacement
                replaced = true
            } }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e("AndroidPlatformStateStorage", "Failed to replace the unreadable boards: ${e.message}")
            throw StorageException("Failed to save boards data", e)
        }
        return replaced
    }

    override suspend fun updateHistoryJson(value: String) {
        updateStringPreference(historyKey, value, "history", "Failed to save history data")
    }

    override suspend fun updateBackgroundRefreshEnabled(enabled: Boolean) {
        updateBooleanPreference(
            backgroundRefreshKey,
            enabled,
            "background refresh",
            "Failed to save background refresh state"
        )
    }

    override suspend fun updateUpdateCheckEnabled(enabled: Boolean) {
        updateBooleanPreference(
            updateCheckKey,
            enabled,
            "update check",
            "Failed to save update check state"
        )
    }

    override suspend fun updateWatchAlertEnabled(enabled: Boolean) {
        updateBooleanPreference(
            watchAlertKey,
            enabled,
            "watch alert",
            "Failed to save watch alert state"
        )
    }

    override suspend fun updateHasShownPostingNotice(shown: Boolean) {
        updateBooleanPreference(
            postingNoticeKey,
            shown,
            "posting notice",
            "Failed to save posting notice state"
        )
    }

    override suspend fun updatePastThreadSearchNoticeHidden(hidden: Boolean) {
        updateBooleanPreference(
            pastThreadSearchNoticeHiddenKey,
            hidden,
            "past thread search notice",
            "Failed to save past thread search notice state"
        )
    }

    override suspend fun updateLightweightModeEnabled(enabled: Boolean) {
        updateBooleanPreference(
            lightweightModeKey,
            enabled,
            "lightweight mode",
            "Failed to save lightweight mode state"
        )
    }

    override suspend fun updateThreadSummaryModeEnabled(enabled: Boolean) {
        updateBooleanPreference(
            threadSummaryModeKey,
            enabled,
            "thread summary mode",
            "Failed to save thread summary mode state"
        )
    }

    override suspend fun updateAiPostFilterEnabled(enabled: Boolean) {
        updateBooleanPreference(
            aiPostFilterKey,
            enabled,
            "AI post filter",
            "Failed to save AI post filter state"
        )
    }

    override suspend fun updateAiCommandEnabled(enabled: Boolean) {
        updateBooleanPreference(
            aiCommandKey,
            enabled,
            "AI command",
            "Failed to save AI command state"
        )
    }

    override suspend fun updateAppLockPasswordHash(value: String) {
        updateStringPreference(
            appLockPasswordHashKey,
            value,
            "app lock password",
            "Failed to save app lock password"
        )
    }

    override suspend fun updateAppLockBiometricEnabled(enabled: Boolean) {
        updateBooleanPreference(
            appLockBiometricEnabledKey,
            enabled,
            "app lock biometric",
            "Failed to save app lock biometric state"
        )
    }

    override suspend fun replaceAppLockPasswordHashIfUnchanged(expected: String, replacement: String): Boolean {
        var replaced = false
        try {
            withContext(dataStoreWrites) { context.dataStore.edit { prefs ->
                replaced = prefs[appLockPasswordHashKey]?.trim() == expected
                if (replaced) prefs[appLockPasswordHashKey] = replacement
            } }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e("AndroidPlatformStateStorage", "Failed to migrate app lock password: ${e.message}")
            throw StorageException("Failed to save app lock password", e)
        }
        return replaced
    }

    override suspend fun updateManualSaveDirectory(directory: String) {
        updateStringPreference(
            manualSaveDirectoryKey,
            directory,
            "manual save directory",
            "Failed to save manual save directory"
        )
    }

    override suspend fun updateAttachmentPickerPreference(preference: String) {
        updateStringPreference(
            attachmentPickerPreferenceKey,
            preference,
            "attachment picker preference",
            "Failed to save attachment picker preference"
        )
    }

    override suspend fun updateSaveDirectorySelection(selection: String) {
        updateStringPreference(
            saveDirectorySelectionKey,
            selection,
            "save directory selection",
            "Failed to save save directory selection"
        )
    }

    override suspend fun updateThreadGalleryTapAction(action: String) {
        updateStringPreference(
            threadGalleryTapActionKey,
            action,
            "thread gallery tap action",
            "Failed to save thread gallery tap action"
        )
    }

    override suspend fun updateThreadGalleryThumbnailMode(mode: String) {
        updateStringPreference(
            threadGalleryThumbnailModeKey,
            mode,
            "thread gallery thumbnail mode",
            "Failed to save thread gallery thumbnail mode"
        )
    }

    override suspend fun updateThemeMode(mode: String) {
        updateStringPreference(
            themeModeKey,
            mode,
            "theme mode",
            "Failed to save theme mode"
        )
    }

    override suspend fun updateThemePalette(palette: String) {
        updateStringPreference(
            themePaletteKey,
            palette,
            "theme palette",
            "Failed to save theme palette"
        )
    }

    override suspend fun updateAppIconVariant(variant: String) {
        updateStringPreference(
            appIconVariantKey,
            variant,
            "app icon variant",
            "Failed to save app icon variant"
        )
    }

    override suspend fun updateThreadDisplayMode(mode: String) {
        updateStringPreference(
            threadDisplayModeKey,
            mode,
            "thread display mode",
            "Failed to save thread display mode"
        )
    }

    override suspend fun updateThreadBodyTextSize(size: String) {
        updateStringPreference(
            threadBodyTextSizeKey,
            size,
            "thread body text size",
            "Failed to save thread body text size"
        )
    }

    override suspend fun updateThreadPostImageSize(size: String) {
        updateStringPreference(
            threadPostImageSizeKey,
            size,
            "thread post image size",
            "Failed to save thread post image size"
        )
    }

    override suspend fun updateCompactThreadHeaderEnabled(enabled: Boolean) {
        updateBooleanPreference(
            compactThreadHeaderEnabledKey,
            enabled,
            "compact thread header state",
            "Failed to save compact thread header state"
        )
    }

    override suspend fun updateCatalogModeMapJson(value: String) {
        updateStringPreference(
            catalogModeMapKey,
            value,
            "catalog mode map",
            "Failed to save catalog mode map"
        )
    }

    override suspend fun updatePrivacyFilterEnabled(enabled: Boolean) {
        updateBooleanPreference(
            privacyFilterKey,
            enabled,
            "privacy filter",
            "Failed to save privacy filter state"
        )
    }

    override suspend fun updateCatalogDisplayStyle(style: String) {
        updateStringPreference(
            displayStyleKey,
            style,
            "catalog display style",
            "Failed to save catalog display style"
        )
    }

    override suspend fun updateCatalogGridColumns(columns: String) {
        updateStringPreference(
            gridColumnsKey,
            columns,
            "catalog grid columns",
            "Failed to save catalog grid columns"
        )
    }

    override suspend fun updateCatalogFetchRows(rows: String) {
        updateStringPreference(
            catalogFetchRowsKey,
            rows,
            "catalog fetch rows",
            "Failed to save catalog fetch rows"
        )
    }

    override suspend fun updateNgHeadersJson(value: String) {
        updateStringPreference(ngHeadersKey, value, "NG headers", "Failed to save NG headers")
    }

    override suspend fun updateNgWordsJson(value: String) {
        updateStringPreference(ngWordsKey, value, "NG words", "Failed to save NG words")
    }

    override suspend fun updateCatalogNgWordsJson(value: String) {
        updateStringPreference(
            catalogNgWordsKey,
            value,
            "catalog NG words",
            "Failed to save catalog NG words"
        )
    }

    override suspend fun updateWatchWordsJson(value: String) {
        updateStringPreference(watchWordsKey, value, "watch words", "Failed to save watch words")
    }

    override suspend fun updateBoardWatchWordsJson(value: String) {
        updateStringPreference(
            boardWatchWordsKey,
            value,
            "board watch words",
            "Failed to save board watch words"
        )
    }

    override suspend fun updateSelfPostIdentifiersJson(value: String) {
        updateStringPreference(
            selfPostIdentifiersKey,
            value,
            "self post identifiers",
            "Failed to save self post identifiers"
        )
    }

    override suspend fun updateThreadMenuConfigJson(value: String) {
        updateStringPreference(
            threadMenuConfigKey,
            value,
            "thread menu config",
            "Failed to save thread menu config"
        )
    }

    override suspend fun updateThreadMenuEntriesConfigJson(value: String) {
        updateStringPreference(
            threadMenuEntriesKey,
            value,
            "thread menu entries",
            "Failed to save thread menu entries"
        )
    }

    override suspend fun updateCatalogNavEntriesConfigJson(value: String) {
        updateStringPreference(
            catalogNavEntriesKey,
            value,
            "catalog nav entries",
            "Failed to save catalog nav entries"
        )
    }

    override suspend fun updateThreadSettingsMenuConfigJson(value: String) {
        updateStringPreference(
            threadSettingsMenuConfigKey,
            value,
            "thread settings menu config",
            "Failed to save thread settings menu config"
        )
    }

    override suspend fun updatePreferredFileManagerPackage(packageName: String) {
        updateStringPreference(
            preferredFileManagerPackageKey,
            packageName,
            "preferred file manager package",
            "Failed to save preferred file manager package"
        )
    }

    override suspend fun updatePreferredFileManagerLabel(label: String) {
        updateStringPreference(
            preferredFileManagerLabelKey,
            label,
            "preferred file manager label",
            "Failed to save preferred file manager label"
        )
    }

    override suspend fun updatePreferredFileManager(packageName: String, label: String) {
        updateStringPreferencePair(
            preferredFileManagerPackageKey,
            packageName,
            preferredFileManagerLabelKey,
            label,
            "preferred file manager pair",
            "Failed to save preferred file manager pair"
        )
    }

    override suspend fun updateLastUsedDeleteKey(value: String) {
        updateStringPreference(
            lastUsedDeleteKeyPreferencesKey,
            value,
            "last used delete key",
            "Failed to save last used delete key"
        )
    }

    override suspend fun seedIfEmpty(seedBundles: AppStateSeedBundles) {
        try {
            withContext(dataStoreWrites) { context.dataStore.edit { prefs -> prefs.seedFrom(seedBundles) } }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e("AndroidPlatformStateStorage", "Failed to seed data: ${e.message}")
            // Re-throw as a more specific exception for caller to handle
            throw StorageException("Failed to initialize default data", e)
        }
    }

    private fun sanitizeManualSaveDirectoryValue(value: String?): String {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isBlank()) return DEFAULT_MANUAL_SAVE_ROOT
        if (trimmed == com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY) return DEFAULT_MANUAL_SAVE_ROOT
        return trimmed
    }

    private fun rethrowIfCancellation(error: Throwable) {
        if (error is CancellationException) throw error
    }
}
