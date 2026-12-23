package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.model.CatalogDisplayStyle
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.normalizeCatalogFetchRows
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveLocation.Companion.toRawString
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadDisplayMode
import com.valoser.futacha.shared.model.ThreadGalleryTapAction
import com.valoser.futacha.shared.model.ThreadGalleryThumbnailMode
import com.valoser.futacha.shared.model.ThreadMenuEntryConfig
import com.valoser.futacha.shared.model.ThreadMenuItemConfig
import com.valoser.futacha.shared.model.ThreadPostImageSize
import com.valoser.futacha.shared.model.ThreadSettingsMenuItemConfig
import com.valoser.futacha.shared.model.normalizeCatalogNavEntries
import com.valoser.futacha.shared.model.normalizeThreadMenuConfig
import com.valoser.futacha.shared.model.normalizeThreadMenuEntries
import com.valoser.futacha.shared.model.normalizeThreadSettingsMenuConfig
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.PreferredFileManager
import com.valoser.futacha.shared.util.SaveDirectorySelection
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/** The longest delete key remembered after a post (a longer one is not remembered, never cut). */
internal const val MAX_REMEMBERED_DELETE_KEY_LENGTH = 8

@MustUseReturnValues
internal class AppStatePreferenceOperations(
    private val storage: PlatformStateStorage,
    private val json: Json,
    private val stringListSerializer: KSerializer<List<String>>,
    private val stringListMapSerializer: KSerializer<Map<String, List<String>>>,
    private val threadMenuConfigSerializer: KSerializer<List<ThreadMenuItemConfig>>,
    private val threadSettingsMenuConfigSerializer: KSerializer<List<ThreadSettingsMenuItemConfig>>,
    private val threadMenuEntriesSerializer: KSerializer<List<ThreadMenuEntryConfig>>,
    private val catalogNavEntriesSerializer: KSerializer<List<CatalogNavEntryConfig>>,
    private val preferredFileManagerFlow: Flow<PreferredFileManager?>,
    private val selfIdentifierMaxEntries: Int,
    private val tag: String,
    private val rethrowIfCancellation: (Throwable) -> Unit,
    private val mutateCatalogModeMap: suspend (
        onReadFailure: (Throwable) -> Unit,
        onWriteFailure: (Throwable) -> Unit,
        transform: (Map<String, CatalogMode>) -> Map<String, CatalogMode>
    ) -> Unit,
    private val mutateSelfPostIdentifierMap: suspend (
        transform: (Map<String, List<String>>) -> Map<String, List<String>>
    ) -> Unit,
    private val mutateBoardWatchWordMap: suspend (
        transform: (Map<String, List<String>>) -> Map<String, List<String>>
    ) -> Unit
) {
    private suspend fun <T> setSimple(
        value: T,
        update: suspend (T) -> Unit,
        label: String
    ): Boolean {
        return setAppStateSimplePreference(
            value = value,
            update = update,
            label = label,
            tag = tag,
            rethrowIfCancellation = rethrowIfCancellation
        )
    }

    private suspend fun <T> setList(
        values: List<T>,
        serializer: KSerializer<List<T>>,
        update: suspend (String) -> Unit,
        label: String
    ): Boolean {
        return setAppStateListPreference(
            values = values,
            serializer = serializer,
            json = json,
            update = update,
            label = label,
            tag = tag,
            rethrowIfCancellation = rethrowIfCancellation
        )
    }

    suspend fun setBackgroundRefreshEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updateBackgroundRefreshEnabled, "background refresh state")
    }

    suspend fun setUpdateCheckEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updateUpdateCheckEnabled, "update check state")
    }

    suspend fun setWatchAlertEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updateWatchAlertEnabled, "watch alert state")
    }

    suspend fun setHasShownPostingNotice(shown: Boolean): Boolean {
        return setSimple(shown, storage::updateHasShownPostingNotice, "posting notice state")
    }

    suspend fun setPastThreadSearchNoticeHidden(hidden: Boolean): Boolean {
        return setSimple(hidden, storage::updatePastThreadSearchNoticeHidden, "past thread search notice state")
    }

    /** Whether the key is stored; false when the write failed (logged) or the key is longer than one remembered. */
    suspend fun setLastUsedDeleteKey(deleteKey: String): Boolean {
        // Never cut: a cut key is not the one a post was sent with. A longer one is not remembered (the screens refuse it
        // before; this is the store's own guard).
        val sanitized = deleteKey.trim().takeIf { it.length <= MAX_REMEMBERED_DELETE_KEY_LENGTH } ?: return false
        return setSimple(sanitized, storage::updateLastUsedDeleteKey, "last used delete key")
    }

    suspend fun setLightweightModeEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updateLightweightModeEnabled, "lightweight mode state")
    }

    suspend fun setThreadSummaryModeEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updateThreadSummaryModeEnabled, "thread summary mode state")
    }

    suspend fun setAiPostFilterEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updateAiPostFilterEnabled, "AI post filter state")
    }

    suspend fun setAiCommandEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updateAiCommandEnabled, "AI command state")
    }

    /** The check for a newer change and the write are one step: a clear between them was written over. */
    private val appLockWrites = kotlinx.coroutines.sync.Mutex()
    private val appLockChanges = java.util.concurrent.atomic.AtomicLong()

    /** The number of a set or a clear of the lock, taken as the person asks for it (before any other thread takes it on). */
    fun askAppLockChange(): Long = appLockChanges.incrementAndGet()

    /**
     * Whether the new password was kept (the recovery screen opens only then, audit 2026-12-08 G25). The hash takes a
     * while: a set or a clear asked for since ([askAppLockChange]) stands, and this one writes nothing over it (解除
     * pressed during it was undone, and the lock came back with a password nobody was told of).
     */
    suspend fun setAppLockPassword(password: String, asked: Long): Boolean {
        val hash = buildAppLockPasswordHashMeasured(password)
        return appLockWrites.withLockOnIo {
            // Replaced by what the person asked for after it: that one is what they were told of.
            if (appLockChanges.get() != asked) true else setSimple(hash, storage::updateAppLockPasswordHash, "app lock password")
        }
    }

    suspend fun migrateAppLockPasswordHash(password: String, verifiedHash: String): Boolean {
        if (!isLegacyAppLockPasswordHash(verifiedHash)) return false
        return try {
            val replacement = buildAppLockPasswordHashMeasured(password)
            storage.replaceAppLockPasswordHashIfUnchanged(verifiedHash, replacement)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(tag, "Failed to migrate app lock password hash: ${e.message}")
            false
        }
    }

    /** Whether the password hash was written blank; a failure is logged, never thrown. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearAppLockPassword(): Boolean {
        // The removed 「生体認証でも解除する」 (owner 2026-12-08): an old "on" is cleared with the lock.
        // Nothing reads it any more, so a failure (logged) changes nothing and the lock itself is still cleared.
        val _ = setSimple(false, storage::updateAppLockBiometricEnabled, "app lock biometric state")
        return appLockWrites.withLockOnIo { setSimple("", storage::updateAppLockPasswordHash, "app lock password") }
    }

    suspend fun setManualSaveDirectory(directory: String): Boolean {
        val sanitized = sanitizeManualSaveDirectoryValue(directory)
        return setSimple(sanitized, storage::updateManualSaveDirectory, "manual save directory")
    }

    suspend fun setManualSaveLocation(location: SaveLocation): Boolean {
        val rawString = location.toRawString()
        return setSimple(rawString, storage::updateManualSaveDirectory, "manual save location")
    }

    suspend fun setAttachmentPickerPreference(preference: AttachmentPickerPreference): Boolean {
        return setSimple(preference.name, storage::updateAttachmentPickerPreference, "attachment picker preference")
    }

    suspend fun setSaveDirectorySelection(selection: SaveDirectorySelection): Boolean {
        return setSimple(selection.name, storage::updateSaveDirectorySelection, "save directory selection")
    }

    suspend fun setThreadGalleryTapAction(action: ThreadGalleryTapAction): Boolean {
        return setSimple(action.name, storage::updateThreadGalleryTapAction, "thread gallery tap action")
    }

    suspend fun setThreadGalleryThumbnailMode(mode: ThreadGalleryThumbnailMode): Boolean {
        return setSimple(mode.name, storage::updateThreadGalleryThumbnailMode, "thread gallery thumbnail mode")
    }

    suspend fun setThemeMode(mode: ThemeMode): Boolean {
        return setSimple(mode.name, storage::updateThemeMode, "theme mode")
    }

    suspend fun setThemePalette(palette: ThemePalette): Boolean {
        return setSimple(palette.name, storage::updateThemePalette, "theme palette")
    }

    suspend fun setAppIconVariant(variant: AppIconVariant): Boolean {
        return setSimple(variant.name, storage::updateAppIconVariant, "app icon variant")
    }

    suspend fun setThreadDisplayMode(mode: ThreadDisplayMode): Boolean {
        return setSimple(mode.name, storage::updateThreadDisplayMode, "thread display mode")
    }

    suspend fun setThreadBodyTextSize(size: ThreadBodyTextSize): Boolean {
        return setSimple(size.name, storage::updateThreadBodyTextSize, "thread body text size")
    }

    suspend fun setThreadPostImageSize(size: ThreadPostImageSize): Boolean {
        return setSimple(size.name, storage::updateThreadPostImageSize, "thread post image size")
    }

    suspend fun setCompactThreadHeaderEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updateCompactThreadHeaderEnabled, "compact thread header state")
    }

    suspend fun setPreferredFileManager(packageName: String?, label: String?): Boolean {
        return setSimple(
            value = packageName.orEmpty() to label.orEmpty(),
            update = { (pkg, currentLabel) -> storage.updatePreferredFileManager(pkg, currentLabel) },
            label = "preferred file manager"
        )
    }

    fun getPreferredFileManager(): Flow<PreferredFileManager?> = preferredFileManagerFlow

    suspend fun setPrivacyFilterEnabled(enabled: Boolean): Boolean {
        return setSimple(enabled, storage::updatePrivacyFilterEnabled, "privacy filter state")
    }

    suspend fun setCatalogDisplayStyle(style: CatalogDisplayStyle): Boolean {
        return setSimple(style.name, storage::updateCatalogDisplayStyle, "catalog display style")
    }

    suspend fun setCatalogGridColumns(columns: Int): Boolean {
        val clamped = columns.coerceIn(MIN_CATALOG_GRID_COLUMNS_VALUE, MAX_CATALOG_GRID_COLUMNS_VALUE)
        return setSimple(clamped.toString(), storage::updateCatalogGridColumns, "catalog grid columns")
    }

    suspend fun setCatalogFetchRows(rows: Int): Boolean {
        val clamped = normalizeCatalogFetchRows(rows)
        return setSimple(clamped.toString(), storage::updateCatalogFetchRows, "catalog fetch rows")
    }

    suspend fun setCatalogMode(boardId: String, mode: CatalogMode): Boolean {
        return setAppStateCatalogMode(
            boardId = boardId,
            mode = mode,
            tag = tag,
            mutateCatalogModeMap = mutateCatalogModeMap
        )
    }

    /** Writes the board's mode under its shared key, taking away the copy under the earlier key (D-B1). */
    suspend fun setCatalogMode(keys: BoardSettingKeys, mode: CatalogMode): Boolean {
        var saved = true
        mutateCatalogModeMap(
            { error -> saved = false; Logger.e(tag, "Failed to read catalog mode map snapshot", error) },
            { error -> saved = false; Logger.e(tag, "Failed to save catalog mode for ${keys.key}: ${mode.name}", error) }
        ) { current ->
            if (current[keys.key] == mode && (keys.legacy == null || keys.legacy !in current)) current
            else current.withBoardSetting(keys, mode)
        }
        return saved
    }

    /**
     * Moves board-keyed settings from the keys earlier versions used to the shared ones ([moves]: earlier key to shared
     * key), in the catalog modes and the board watch words. The earlier value replaces one under the shared key (it is
     * the one the person set last: the shared key is only written after this move, which also takes the earlier key
     * away). Fails when a map cannot be read or written, so the migration runs again.
     */
    suspend fun moveBoardKeyedSettings(moves: Map<String, String>, boardWatchWords: Boolean) {
        if (moves.isEmpty()) return
        fun <V> Map<String, V>.moved(): Map<String, V> {
            if (moves.keys.none(::containsKey)) return this
            val next = LinkedHashMap(this)
            moves.forEach { (from, to) -> next.remove(from)?.let { value -> next[to] = value } }
            return next
        }
        mutateCatalogModeMap({ error -> throw error }, { error -> throw error }) { current -> current.moved() }
        if (boardWatchWords) mutateBoardWatchWordMap { current -> current.moved() }
    }

    /** True when the list was written. */
    suspend fun setNgHeaders(headers: List<String>): Boolean {
        return setList(normalizeStoredStringList(headers), stringListSerializer, storage::updateNgHeadersJson, "NG headers")
    }

    /** True when the list was written. */
    suspend fun setNgWords(words: List<String>): Boolean {
        return setList(normalizeStoredStringList(words), stringListSerializer, storage::updateNgWordsJson, "NG words")
    }

    /** True when the list was written. */
    suspend fun setCatalogNgWords(words: List<String>): Boolean {
        return setList(normalizeStoredStringList(words), stringListSerializer, storage::updateCatalogNgWordsJson, "catalog NG words")
    }

    /** True when the list was written. */
    suspend fun setWatchWords(words: List<String>): Boolean {
        return setList(normalizeStoredStringList(words), stringListSerializer, storage::updateWatchWordsJson, "watch words")
    }

    /** True when the board's words were written. */
    suspend fun setBoardWatchWords(boardId: String, words: List<String>): Boolean {
        val normalizedBoardId = boardId.trim()
        if (normalizedBoardId.isBlank()) {
            Logger.w(tag, "Ignoring board watch words update with blank boardId")
            return false
        }
        val sanitizedWords = normalizeStoredStringList(words)
        return try {
            mutateBoardWatchWordMap { current ->
                current + (normalizedBoardId to sanitizedWords)
            }
            true
        } catch (error: Exception) {
            rethrowIfCancellation(error)
            Logger.e(tag, "Failed to save board watch words for $normalizedBoardId (${sanitizedWords.size})", error)
            false
        }
    }

    /** Writes the board's own watch words under its shared key, taking away the copy under the earlier key (D-B1). */
    suspend fun setBoardWatchWords(keys: BoardSettingKeys, words: List<String>): Boolean {
        val sanitizedWords = normalizeStoredStringList(words)
        return try {
            mutateBoardWatchWordMap { current -> current.withBoardSetting(keys, sanitizedWords) }
            true
        } catch (error: Exception) {
            rethrowIfCancellation(error)
            Logger.e(tag, "Failed to save board watch words for ${keys.key} (${sanitizedWords.size})", error)
            false
        }
    }

    /** Whether it was written. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearBoardWatchWordsOverride(keys: BoardSettingKeys): Boolean {
        return try {
            mutateBoardWatchWordMap { current -> current.withoutBoardSetting(keys) }
            true
        } catch (error: Exception) {
            rethrowIfCancellation(error)
            Logger.e(tag, "Failed to clear board watch words override for ${keys.key}", error)
            false
        }
    }

    /** Whether it was written. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearBoardWatchWordsOverride(boardId: String): Boolean {
        val normalizedBoardId = boardId.trim()
        if (normalizedBoardId.isBlank()) {
            Logger.w(tag, "Ignoring board watch words override clear with blank boardId")
            return false
        }
        return try {
            mutateBoardWatchWordMap { current -> current - normalizedBoardId }
            true
        } catch (error: Exception) {
            rethrowIfCancellation(error)
            Logger.e(tag, "Failed to clear board watch words override for $normalizedBoardId", error)
            false
        }
    }

    suspend fun setThreadMenuConfig(config: List<ThreadMenuItemConfig>): Boolean {
        val normalized = normalizeThreadMenuConfig(config)
        return setList(normalized, threadMenuConfigSerializer, storage::updateThreadMenuConfigJson, "thread menu config")
    }

    suspend fun setThreadSettingsMenuConfig(config: List<ThreadSettingsMenuItemConfig>): Boolean {
        val normalized = normalizeThreadSettingsMenuConfig(config)
        return setList(normalized, threadSettingsMenuConfigSerializer, storage::updateThreadSettingsMenuConfigJson, "thread settings menu config")
    }

    suspend fun setThreadMenuEntries(config: List<ThreadMenuEntryConfig>): Boolean {
        val normalized = normalizeThreadMenuEntries(config)
        return setList(normalized, threadMenuEntriesSerializer, storage::updateThreadMenuEntriesConfigJson, "thread menu entries")
    }

    suspend fun setCatalogNavEntries(config: List<CatalogNavEntryConfig>): Boolean {
        val normalized = normalizeCatalogNavEntries(config)
        return setList(normalized, catalogNavEntriesSerializer, storage::updateCatalogNavEntriesConfigJson, "catalog nav entries")
    }

    suspend fun addSelfPostIdentifier(threadId: String, identifier: String, boardId: String? = null) {
        addAppStateSelfPostIdentifier(
            threadId = threadId,
            identifier = identifier,
            boardId = boardId,
            maxEntries = selfIdentifierMaxEntries,
            mutateSelfPostIdentifierMap = mutateSelfPostIdentifierMap
        )
    }

    suspend fun removeSelfPostIdentifiersForThread(threadId: String, boardId: String? = null) {
        removeAppStateSelfPostIdentifiersForThread(
            threadId = threadId,
            boardId = boardId,
            mutateSelfPostIdentifierMap = mutateSelfPostIdentifierMap
        )
    }

    /** [removeSelfPostIdentifiersForThread] for several threads with one write (threadId to boardId). */
    suspend fun removeSelfPostIdentifiersForThreads(threads: Collection<Pair<String, String?>>) {
        if (threads.isEmpty()) return
        mutateSelfPostIdentifierMap { currentMap ->
            threads.fold(currentMap) { map, (threadId, boardId) -> removeSelfPostIdentifiersFromMap(map, threadId, boardId) }
        }
    }

    suspend fun clearSelfPostIdentifiers() {
        clearAppStateSelfPostIdentifiers(mutateSelfPostIdentifierMap)
    }
}
