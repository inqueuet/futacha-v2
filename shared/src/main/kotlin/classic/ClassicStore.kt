package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import com.valoser.futacha.shared.mode.ExperienceProfile

const val MAX_COMPAT_PREFERENCE_KEY_CHARS = 300
const val MAX_COMPAT_PREFERENCE_VALUE_CHARS = 20_000

fun isValidCompatPreference(key: String, value: String): Boolean =
    key.startsWith("compat.") &&
        key.length <= MAX_COMPAT_PREFERENCE_KEY_CHARS &&
        value.length <= MAX_COMPAT_PREFERENCE_VALUE_CHARS

fun requireValidCompatPreference(key: String, value: String) {
    require(isValidCompatPreference(key, value)) { "Compatibility preference is invalid or too large" }
}

/** Key prefix of the shared data layer's rows ([ClassicStore.loadSharedData]). */
const val CLASSIC_SHARED_DATA_KEY_PREFIX = "shared."

fun requireValidCompatSharedDataKey(key: String) {
    require(key.startsWith(CLASSIC_SHARED_DATA_KEY_PREFIX) && key.length in (CLASSIC_SHARED_DATA_KEY_PREFIX.length + 1)..MAX_COMPAT_PREFERENCE_KEY_CHARS) {
        "Shared data key is invalid"
    }
}

/**
 * としあき(仮)'s per-board "そ順"/"監視" order (ui/compat/ToshiakiCatalogExtraMode.kt). The stores remove it with the
 * board, so a board added again starts in its own order.
 */
fun classicCatalogExtraModePreferenceKey(boardKey: String): String = "compat.catalog.extraMode.$boardKey"

private val ALWAYS_LOADED_COMPAT_STORE: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
private val NEVER_FAILED_COMPAT_STORE: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

@MustUseReturnValues
interface ClassicStore {
    val boards: Flow<List<ClassicBoard>>
    val tabs: Flow<List<ClassicTab>>
    val history: Flow<List<ClassicHistoryEntry>>
    val workspace: Flow<ClassicWorkspaceRecord>
    val preferences: Flow<Map<String, String>>
    val ngRules: Flow<List<ClassicNgRule>>

    /**
     * True once the observable values above reflect persisted data. A store
     * that loads asynchronously starts with empty placeholders; callers must
     * not treat those as the user's settings (theme, NG rules, save location)
     * or write defaults over them. Stores that load synchronously keep this
     * default.
     */
    val isLoaded: StateFlow<Boolean> get() = ALWAYS_LOADED_COMPAT_STORE

    /**
     * True while the last load failed and [isLoaded] stays false. The placeholders are
     * never published as the user's data, so the app must offer [retryLoading] instead
     * of waiting forever (M74). Stores that load synchronously never fail this way.
     */
    val loadFailed: StateFlow<Boolean> get() = NEVER_FAILED_COMPAT_STORE

    /** Retries a failed load. Failures are reported through [loadFailed], not thrown. */
    suspend fun retryLoading() {}

    /**
     * Whether this store can hold the bundled tutorial board (example.com). The iOS and desktop stores keep it
     * (under img.2chan.net/t/), so its absence there means the user deleted it in としあき(仮). The Android store
     * accepts official boards only and never holds it: there its absence says nothing, and the board
     * synchronization keeps the AppState's tutorial ([synchronizeModernBoardsFromCompatibility]).
     */
    val holdsBundledTutorialBoard: Boolean get() = true

    @IgnorableReturnValue // whether boards were added; a failure throws
    suspend fun bootstrapBoardsIfNeeded(modernBoards: List<BoardSummary>): Boolean
    suspend fun rememberModernBoardAliases(modernBoards: List<BoardSummary>) {}
    @IgnorableReturnValue // the count is for reports; a failure throws
    suspend fun importModernBoards(modernBoards: List<BoardSummary>): Int
    @IgnorableReturnValue // the count is for reports; a failure throws
    suspend fun importModernHistory(
        modernHistory: List<com.valoser.futacha.shared.model.ThreadHistoryEntry>
    ): Int = 0
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun upsertBoard(board: ClassicBoard)
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun upsertBoards(boards: List<ClassicBoard>) {
        boards.forEach { board -> upsertBoard(board) }
    }
    suspend fun reorderBoards(orderedKeys: List<String>)
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteBoard(boardKey: String)

    /**
     * Stores [tab] (and [historyEntry]) and, when [select], makes it the selected tab. 「タブに追加する」 passes
     * select = false: the tab the person is on stays selected (audit2 S17A-02).
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun openTab(tab: ClassicTab, historyEntry: ClassicHistoryEntry? = null, select: Boolean = true)
    /**
     * D-B4: adds the tabs not yet present, as one change, without selecting one, trimming or touching the history.
     * For a mode that keeps its own tab strip and shows those tabs to the others. Returns how many were added.
     */
    @IgnorableReturnValue // the count is for reports; a failure throws
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun addTabsIfAbsent(tabs: List<ClassicTab>, expectedPreferences: Map<String, String?> = emptyMap()): Int = 0

    @com.valoser.futacha.shared.util.OutlivesTheScreen

    suspend fun updateTab(tab: ClassicTab)

    /**
     * Applies [transform] to the current stored tab and returns whether it was
     * written. Background refreshers must use this instead of [updateTab] with a
     * copy taken before a slow request: that copy rolls back read counts and
     * favourites changed meanwhile, and [updateTab] re-adds a closed tab.
     *
     * A missing tab is never created. [transform] returns null for "no change".
     * Key, canonical URL and scroll anchor always keep their current values.
     * Stores override this to run inside their write lock; this default is for
     * test doubles only.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun updateTabIfPresent(tabKey: String, transform: (ClassicTab) -> ClassicTab?): TabUpdate {
        val current = tabs.first().firstOrNull { it.key == tabKey } ?: return TabUpdate.Gone
        val next = transform(current)?.pinnedTo(current) ?: return TabUpdate.Unchanged
        updateTab(next)
        return TabUpdate.Written
    }
    suspend fun selectTab(tabKey: String?)
    /**
     * Closes the tabs and adds one record to the closed-tab record (plan B6: at most [CLASSIC_CLOSED_BATCH_MAX] records,
     * kept 24 hours; the undo notice is [ClosedTabBatch.noticeDeadlineEpochMillis]). [closedBy] is the mode closing them.
     */
    @IgnorableReturnValue // the batch is for the undo notice; a failure throws
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun closeTabs(
        tabKeys: Set<String>,
        nowEpochMillis: Long,
        finalScrollAnchors: Map<String, ScrollAnchor> = emptyMap(),
        closedBy: String? = null
    ): ClosedTabBatch?

    /**
     * Brings back the stored record with [batch]'s id and removes it, in one change. A record already brought back
     * (or gone) does nothing: ふたちゃ's undo and another mode's restore may name the same record. A tab open again
     * meanwhile is not overwritten ([classicRestoredTab]).
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun restoreClosedTabs(batch: ClosedTabBatch)

    /** The newest record whose undo notice still shows; expired records are dropped. */
    suspend fun loadPendingClosedTabs(nowEpochMillis: Long): ClosedTabBatch?

    /**
     * Plan B6 (§1-4): brings back the newest record [profile] closed or showed a tab of, and removes it, in one
     * change. Null when there is none, or when it was closed before [closedSinceEpochMillis] (it stays: something else
     * was closed after it). Stores that do not keep the record return null.
     */
    suspend fun popClosedTabBatch(
        profile: String, nowEpochMillis: Long, closedSinceEpochMillis: Long = Long.MIN_VALUE
    ): ClosedTabBatch? = null

    /** The number of records [profile] could bring back with [popClosedTabBatch]. */
    suspend fun countClosedTabBatches(profile: String, nowEpochMillis: Long): Int = 0

    /**
     * Plan B6: opens [tab] as a shared tab in one change. An existing tab keeps its star, `insertedAt` and the
     * modes' marks ([mergeCompatReopenedTab]); [profile]'s mark is added at [placement] when it has none; [board]
     * is added when the store does not have it yet (G2: an official board reached other than by the mirror).
     * Returns false when the tab could not be stored (no board).
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun openSharedTab(
        tab: ClassicTab,
        profile: String?,
        placement: ClassicTabPlacement = ClassicTabPlacement.LAST,
        select: Boolean = false,
        board: ClassicBoard? = null
    ): Boolean {
        if (board != null && boards.first().none { it.key == board.key }) upsertBoard(board)
        if (boards.first().none { it.key == tab.boardKey }) return false
        val existing = tabs.first().firstOrNull { it.key == tab.key }
        // Whether the tab is there is read just below (another writer may have added it meanwhile).
        if (existing == null) {
            val _ = addTabsIfAbsent(listOf(tab), emptyMap())
        } else {
            val _ = updateTabIfPresent(tab.key) { current -> mergeCompatReopenedTab(current, tab).takeIf { it != current } }
        }
        if (tabs.first().none { it.key == tab.key }) return false
        if (profile != null) {
            replaceTabViews(profile, classicViewsWith(loadTabViews(profile), profile, tab.key, placement, tab.insertedAtEpochMillis))
        }
        if (select) selectTab(tab.key)
        return true
    }

    suspend fun upsertHistory(entry: ClassicHistoryEntry)

    /**
     * History counterpart of [updateTabIfPresent]: a deleted entry stays deleted
     * and newer titles or visit times are not overwritten by an old copy.
     */
    @IgnorableReturnValue // false only means the entry is gone (deleted meanwhile); a failure throws
    suspend fun updateHistoryIfPresent(
        canonicalUrl: String,
        transform: (ClassicHistoryEntry) -> ClassicHistoryEntry?
    ): Boolean {
        val current = history.first().firstOrNull { it.canonicalUrl == canonicalUrl } ?: return false
        val next = transform(current)?.copy(canonicalUrl = current.canonicalUrl) ?: return false
        upsertHistory(next)
        return true
    }
    /**
     * Applies a catalog's reply counts to the stored tabs and history entries, with the same
     * rules as [applyCatalogReplyCount] per tab (counts only grow; missing rows are never
     * created), and returns how many tabs changed. Stores that rewrite their whole state per
     * change (iOS, desktop) should override this to persist once; this default does one
     * tab-and-history write pair per update.
     */
    @IgnorableReturnValue // the count is for reports; a failure throws
    suspend fun applyCatalogReplyCounts(updates: List<ClassicCatalogReplyCountUpdate>): Int =
        applyCatalogReplyCountsOneByOne(updates)
    /** Called on thread activation, before any network request completes. */
    suspend fun recordHistoryVisit(entry: ClassicHistoryEntry)
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteHistory(canonicalUrl: String)
    /**
     * Several rows in one change (re-audit M27: one by one, each row re-read and published the whole history). Stores
     * override it with one write; this default keeps other stores working.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteHistories(canonicalUrls: Collection<String>) {
        canonicalUrls.forEach { deleteHistory(it) }
    }
    /**
     * Forgets the deletions of [canonicalUrls] (plan B3): a thread the person opened again, or history they chose to
     * restore, comes back here whatever the times say (a clock set back left a newer tombstone than the visit). Other
     * stores (test doubles) keep no tombstones.
     */
    suspend fun forgetHistoryTombstones(canonicalUrls: Collection<String>) {}

    /**
     * The shared tabs [profile]'s screen shows now (plan B4): the tab trim leaves them alone. Memory only; an empty set
     * forgets the mode's. Test doubles that never trim ignore it.
     */
    fun setScreenHeldTabs(profile: ExperienceProfile, keys: Set<String>) {}
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun clearHistory()

    @com.valoser.futacha.shared.util.OutlivesTheScreen

    suspend fun saveDraft(draft: ClassicReplyDraft)
    suspend fun loadDraft(tabKey: String): ClassicReplyDraft?

    /**
     * Changes the reply draft of [tabKey] from what is stored, read and written in one change: [edit] gets the stored
     * draft (null: none) and returns the one to store (null: leave it). Answers what was stored. A change made from a
     * draft read before (loadDraft, then saveDraft) put back that older copy over what the form wrote in between.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun editDraft(tabKey: String, edit: (ClassicReplyDraft?) -> ClassicReplyDraft?): ClassicReplyDraft?
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteDraft(tabKey: String)

    /**
     * As [editDraft], where [change] may also remove the draft: it sees the stored row (null: none) and answers what
     * becomes of it, in the same change as the write. A store of the app does it in one transaction; this default (for
     * the tests' stores) reads and then writes. Answers what was done.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun changeDraft(tabKey: String, change: (ClassicReplyDraft?) -> DraftChange<ClassicReplyDraft>): DraftChange<ClassicReplyDraft> =
        change(loadDraft(tabKey)).also { done ->
            when (done) {
                is DraftChange.Store -> saveDraft(done.row)
                DraftChange.Remove -> deleteDraft(tabKey)
                DraftChange.Leave -> Unit
            }
        }

    /**
     * Copies the own drafts of [profile] (ふたばー風) into the shared reply drafts, deciding each tab from the store's
     * record of what the mode wrote, in one change with the writes ([classicDraftMirrorStep]). [drafts] maps a tab key to
     * the mode's draft (null: none, sent or thrown away); with [complete] it holds every draft of the mode and a recorded
     * tab missing from it counts as none. [claims] take over rows the mode opened its writing with, while they stay as seen.
     * A failure throws and changes nothing.
     */
    suspend fun mirrorModeDrafts(
        profile: String,
        drafts: Map<String, ModeDraftText?>,
        complete: Boolean,
        claims: List<DraftMirrorClaim> = emptyList()
    ) {}

    @com.valoser.futacha.shared.util.OutlivesTheScreen

    suspend fun saveBuildDraft(draft: ClassicBuildDraft)
    suspend fun loadBuildDraft(boardKey: String): ClassicBuildDraft?

    /** As [editDraft], for the new-thread draft of [boardKey]. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun editBuildDraft(boardKey: String, edit: (ClassicBuildDraft?) -> ClassicBuildDraft?): ClassicBuildDraft?
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteBuildDraft(boardKey: String)

    /** As [changeDraft], for the new-thread draft of [boardKey]. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun changeBuildDraft(boardKey: String, change: (ClassicBuildDraft?) -> DraftChange<ClassicBuildDraft>): DraftChange<ClassicBuildDraft> =
        change(loadBuildDraft(boardKey)).also { done ->
            when (done) {
                is DraftChange.Store -> saveBuildDraft(done.row)
                DraftChange.Remove -> deleteBuildDraft(boardKey)
                DraftChange.Leave -> Unit
            }
        }

    /** Saves the body unless an equal or newer revision is stored; the tab gets the revision kept and [replyCount]. */
    suspend fun saveThreadSnapshot(snapshot: ClassicThreadSnapshot, replyCount: TabReplyCount): ThreadSnapshotSave
    suspend fun loadThreadSnapshot(tabKey: String): ClassicThreadSnapshot?

    /**
     * Marks [postNo] of the body stored for [tabKey] as deleted by its poster (only its picture when [imageOnly]), read
     * and written in one step, one revision after the stored one: the screen's copy may be older than the body stored (a
     * 「リロード前に戻す」, a screen left behind), and saving it with the clock's time as its revision replaced the newer
     * posts. A newer body saved later (the board's own) still replaces this one. Gives the body as stored after, or null
     * when no stored body holds the post.
     */
    suspend fun markOwnPostDeleted(tabKey: String, postNo: String, imageOnly: Boolean): ClassicThreadSnapshot? =
        throw UnsupportedOperationException("markOwnPostDeleted")
    /** Read a cached body by canonical Futaba URL so both UIs share it. */
    suspend fun loadThreadSnapshotByCanonicalUrl(canonicalUrl: String): ClassicThreadSnapshot? = null
    /** Store a modern-mode response in the shared compatibility body cache; an open tab gets [replyCount]. */
    suspend fun saveSharedThreadSnapshot(
        canonicalUrl: String,
        originalUrl: String,
        boardName: String,
        title: String,
        thumbnailUrl: String?,
        snapshot: ClassicThreadSnapshot,
        replyCount: TabReplyCount,
    ): SharedThreadSnapshotSave
    suspend fun threadSnapshotCacheUsageBytes(): Long
    /**
     * The person's clear of cached thread bodies only (tabs, history, drafts and closed Undo payloads remain). Gives the
     * bytes it removed; a failure is thrown.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @IgnorableReturnValue
    suspend fun clearThreadSnapshotCache(): Long
    suspend fun updateScrollAnchor(tabKey: String, anchor: ScrollAnchor)
    suspend fun updateWorkspace(record: ClassicWorkspaceRecord)

    suspend fun loadCatalogPreference(boardKey: String): ClassicCatalogPreference
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun saveCatalogPreference(preference: ClassicCatalogPreference)
    /**
     * Stale when an equal or newer snapshot already exists for this board/sort. With [dropped] on, the threads that left
     * the list are recorded (see [CatalogDroppedTracking.On]).
     */
    suspend fun saveCatalogSnapshot(
        snapshot: ClassicCatalogSnapshot,
        dropped: CatalogDroppedTracking = CatalogDroppedTracking.Off,
    ): CatalogSnapshotSave

    /**
     * Saves [snapshot] as the next generation only when the stored one is still the one read ([readRevision], null when
     * none was stored), at a revision the store gives after it ([snapshot]'s revision when that is later). A catalog
     * computed from an older generation (the reply marks, the threads that left) is refused, to be read again.
     */
    suspend fun saveCatalogSnapshotAfter(
        readRevision: Long?,
        snapshot: ClassicCatalogSnapshot,
        dropped: CatalogDroppedTracking,
    ): CatalogSaveAfterRead
    /**
     * Loads a catalog generation in newest-first order. `generation = 0` is
     * the current snapshot, `1` is the state before the last reload, and so
     * on. The compatibility UI intentionally exposes only four previous
     * generations even though stores retain six for crash-safe rotation.
     */
    suspend fun loadCatalogSnapshot(
        boardKey: String,
        sort: ClassicCatalogSort,
        generation: Int = 0
    ): ClassicCatalogSnapshot?
    suspend fun loadDroppedCatalogItems(boardKey: String): List<ClassicDroppedCatalogItem>

    /**
     * Records [dropped] as threads that left the board's catalog, and takes those of [listedThreadIds] (listed again) off
     * the record, for a catalog that is not kept as a generation. A board the store does not know keeps no record.
     */
    suspend fun recordDroppedCatalogItems(boardKey: String, listedThreadIds: Set<String>, dropped: List<ClassicDroppedCatalogItem>)
    /** The person's delete of the dropped threads of one class; the screen says a failure. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @IgnorableReturnValue // the count is for reports; a failure throws
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteDroppedCatalogItems(
        boardKey: String,
        classification: ClassicCatalogDroppedClass
    ): Int

    /**
     * The shared data layer's own rows (D-B1, docs/futaber-evolution-data-2026-10-31.md §3.1): the board
     * synchronization's record (the deleted boards and the boards it last saw) and the migration marks, under keys
     * starting with [CLASSIC_SHARED_DATA_KEY_PREFIX]. They are not settings: they are not in the settings backup and
     * do not count against Android's read of the settings rows (Android `compat_metadata`, the iOS / desktop state).
     */
    suspend fun loadSharedData(): Map<String, String>

    /** Writes [values] as one change; a null value removes the key. Every key starts with [CLASSIC_SHARED_DATA_KEY_PREFIX]. */
    suspend fun saveSharedData(values: Map<String, String?>)

    /**
     * D-B4: one mode's mark and order on the shared tabs (Android `compat_tab_view`). Only views of tabs that exist
     * are returned; a view goes with its tab. Stores that do not keep them return nothing and ignore writes.
     */
    suspend fun loadTabViews(profile: String): List<ClassicSharedTabView> = emptyList()

    /** Plan B6: every mode's views of the tabs that exist, updated when the views or the tabs change. */
    val tabViews: Flow<List<ClassicSharedTabView>> get() = flowOf(emptyList())

    /** Replaces every view of [profile] with [views] (views of tabs that do not exist are dropped); one change. */
    suspend fun replaceTabViews(profile: String, views: List<ClassicSharedTabView>) {}

    /**
     * Plan B7a: false while the shared data migration stages run (a screen waits before reading what a stage moves, so
     * a tab is not shown twice or not at all meanwhile). Stores that do not run them are always settled.
     */
    val sharedMigrationsSettled: StateFlow<Boolean> get() = CLASSIC_ALWAYS_SETTLED

    /** Set by [com.valoser.futacha.shared.state.shareddata.runSharedDataMigrations] around the stages. */
    fun setSharedMigrationsSettled(settled: Boolean) {}

    suspend fun loadPreference(key: String): String?
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun savePreference(key: String, value: String)

    /**
     * Writes several preferences as one change; a null value removes the key.
     * Stores override this to persist once (iOS and desktop rewrite their whole
     * state per change). This default is for test doubles.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun savePreferences(values: Map<String, String?>) {
        values.forEach { (key, value) -> savePreference(key, value ?: "") }
    }

    /**
     * Removes the own-post marks of the threads [tabKeys] and the catalog counts of the boards [boardKeys] that nothing
     * references any more: no open tab, no closed tab that can come back, no history row, no board. The check and the
     * removal are one transaction, so a reference that moved (a tab closed into the history) or came back in between keeps
     * its marks. Gives the keys removed. This default is for test doubles.
     */
    suspend fun removeUnreferencedMarkers(tabKeys: Set<String>, boardKeys: Set<String>): Set<String> {
        if (tabKeys.isEmpty() && boardKeys.isEmpty()) return emptySet()
        val referencedTabs = classicReferencedOwnPostTabKeys(tabs.first(), history.first(), pendingClose = null)
        val referencedBoards = boards.first().mapTo(HashSet(), ClassicBoard::key)
        val deletions = classicDroppedReferencePreferenceDeletions(preferences.first(), tabKeys - referencedTabs, boardKeys - referencedBoards)
        if (deletions.isNotEmpty()) savePreferences(deletions)
        return deletions.keys
    }

    /**
     * Removes each key of [expected] only while it still holds the value given for it (a value shown to the user and
     * confirmed: one that changed meanwhile is not theirs to remove). Gives the keys removed. Stores check and remove
     * in one transaction; this default is for test doubles.
     */
    /**
     * Writes [values] as one change, only while each key of [expected] still holds the value given for it (null and
     * empty both mean "not set"), checked in the same transaction as the write. Gives whether it wrote. Stores check
     * and write in one transaction; this default is for test doubles.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun savePreferencesIfUnchanged(expected: Map<String, String?>, values: Map<String, String?>): Boolean {
        if (expected.any { (key, value) -> loadPreference(key).orEmpty() != value.orEmpty() }) return false
        savePreferences(values)
        return true
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen

    suspend fun removePreferencesIfUnchanged(expected: Map<String, String>): Set<String> {
        val same = expected.filter { (key, value) -> loadPreference(key) == value }
        if (same.isNotEmpty()) savePreferences(same.mapValues { null })
        return same.keys
    }

    /**
     * Catalog image hashes by [classicImagePhashCachePreferenceKey]. They are a
     * bounded cache in their own table, not preferences: stored as preferences
     * they grew without limit, were rewritten with the whole iOS state on each
     * save and pushed real settings past the 4096-preference limit. Stores
     * without a cache table (test doubles) keep nothing.
     */
    suspend fun loadImagePhashes(keys: Collection<String>): Map<String, String> = emptyMap()

    suspend fun saveImagePhashes(entries: Map<String, String>) {}

    /**
     * Export/import user settings only. Implementations that cannot persist a
     * portable file may keep the default unsupported behavior; Android's
     * compatibility store provides the transactional implementation.
     */
    suspend fun exportSettingsBackup(): String =
        error("互換モードのバックアップはこのプラットフォームでは利用できません")

    /** One of the two files the person saves on their own, read in one transaction and size-checked alone. */
    suspend fun exportSettingsBackupPart(part: SettingsBackupPart): SettingsBackupFile =
        error("互換モードのバックアップはこのプラットフォームでは利用できません")

    suspend fun importSettingsBackup(
        payload: String,
        restoreUserSettings: Boolean = true,
        restoreNgRules: Boolean = true
    ): ClassicSettingsBackupImportReport =
        error("互換モードの復元はこのプラットフォームでは利用できません")

    /** The switch's ticket while it is "ON", null while it is off. Taken when a view or a run starts; a failure throws. */
    suspend fun archiveReportTicket(): ArchiveReportTicket?

    /** Whether [ticket] is still the switch's current one: read right before each send. A failure throws. */
    suspend fun archiveReportTicketCurrent(ticket: ArchiveReportTicket): Boolean

    /**
     * Notes a viewed thread, in the same transaction that checks [ticket] is still the switch's current one; with a stale
     * ticket nothing is noted (inserted false, nothing counted).
     */
    suspend fun enqueueArchiveReport(
        rawThreadUrl: String,
        nowEpochMillis: Long,
        ticket: ArchiveReportTicket,
    ): ArchiveReportEnqueueResult
    /** Runs the bounded 4,500 -> 4,000 outbox cleanup from a background worker. */
    suspend fun maintainArchiveReportOutbox(nowEpochMillis: Long): Int
    @IgnorableReturnValue // the count is for reports; a failure throws
    suspend fun recoverStaleArchiveReports(nowEpochMillis: Long): Int
    suspend fun claimArchiveReportBatch(nowEpochMillis: Long, newRequestId: String): ArchiveReportOutboxBatch?
    suspend fun reassignSendingArchiveReportBatch(
        oldRequestId: String,
        payload: ArchiveReportPayload,
        nowEpochMillis: Long
    ): Boolean
    suspend fun splitSendingArchiveReportBatch(
        oldRequestId: String,
        first: ArchiveReportPayload,
        second: ArchiveReportPayload,
        nowEpochMillis: Long
    ): Boolean
    @IgnorableReturnValue // the count of rows changed (0: the row is gone); a failure throws
    suspend fun markArchiveReportAccepted(requestId: String, nowEpochMillis: Long): Int
    @IgnorableReturnValue // the count of rows changed (0: the row is gone); a failure throws
    suspend fun markArchiveReportRetry(requestId: String, nextAttemptAt: Long, errorCode: String): Int
    suspend fun markArchiveReportBatchForSplit(requestId: String, nowEpochMillis: Long): Int

    /**
     * Puts a claimed batch back, unsent and not counted as an attempt, to go first when the switch is on again (the run
     * found the switch turned off before sending it).
     */
    @IgnorableReturnValue // the count of rows changed (0: the row is gone); a failure throws
    suspend fun releaseArchiveReportBatch(requestId: String, nowEpochMillis: Long): Int
    @IgnorableReturnValue // the count of rows changed (0: the row is gone); a failure throws
    suspend fun markArchiveReportAbandoned(requestId: String, nowEpochMillis: Long, errorCode: String): Int
    suspend fun archiveReportOutboxStats(): ArchiveReportOutboxStats
    suspend fun archiveReportNextAttemptAt(): Long?
    /** The person's erase of every archive-report row, unsent ones too. Gives the rows removed; a failure is thrown. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @IgnorableReturnValue
    suspend fun clearArchiveReportOutbox(): Int

    suspend fun loadToolbar(surface: ClassicToolbarSurface): List<ClassicToolbarItem>
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun saveToolbar(surface: ClassicToolbarSurface, items: List<ClassicToolbarItem>)

    /** Returns false when the board/tab scope disappeared before the write. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun upsertNgRule(rule: ClassicNgRule): Boolean
    /** Replaces one existing rule atomically, preserving it on invalid scope, collision or write failure. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun replaceNgRule(previousRuleId: String, rule: ClassicNgRule): Boolean
    /**
     * Gives the picture rule [ruleId] the hashes of its picture's trimmed forms, when it is still there and has none (a rule
     * registered before they were made). One operation: a rule deleted or edited meanwhile is neither brought back nor undone.
     */
    suspend fun fillTrimmedHashes(ruleId: String, trimmedHashes: List<String>)
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteNgRule(ruleId: String)

    /** Deletes a set of NG rules as one logical user action. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun deleteNgRules(ruleIds: Collection<String>) {
        for (ruleId in ruleIds) deleteNgRule(ruleId)
    }
}

/**
 * Replaces [previousRuleId] with [rule] as one write, so a failed write or a scope gone meanwhile keeps the old rule
 * (L139: the old rule was deleted first). An edit into a rule that is already there makes the two that one, as the
 * delete-then-write did; the old one goes only once that one is written.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
suspend fun ClassicStore.replaceNgRuleMerging(previousRuleId: String, rule: ClassicNgRule): Boolean =
    replaceNgRule(previousRuleId, rule) ||
        (rule.id != previousRuleId && ngRules.first().any { it.id == rule.id } &&
            upsertNgRule(rule).also { written -> if (written) deleteNgRule(previousRuleId) })

/** Keeps the identity and the durable scroll anchor of the stored tab. */
fun ClassicTab.pinnedTo(current: ClassicTab): ClassicTab =
    copy(key = current.key, canonicalUrl = current.canonicalUrl, scrollAnchor = current.scrollAnchor)

/**
 * Patches only [tabKey]'s scroll anchor in a published (sorted) tab list, as Android's store does on a
 * scroll stop (L80). The receiver is returned unchanged when nothing differs and every other element
 * keeps its identity; the anchor is no sort key, so the order stays without sorting again.
 */
internal fun List<ClassicTab>.withCompatTabScrollAnchor(tabKey: String, anchor: ScrollAnchor): List<ClassicTab> {
    if (none { it.key == tabKey && it.scrollAnchor != anchor }) return this
    return map { if (it.key == tabKey && it.scrollAnchor != anchor) it.copy(scrollAnchor = anchor) else it }
}

/** History counterpart of [withCompatTabScrollAnchor], matched by canonical URL. */
internal fun List<ClassicHistoryEntry>.withCompatHistoryScrollAnchor(
    canonicalUrl: String,
    anchor: ScrollAnchor
): List<ClassicHistoryEntry> {
    if (none { it.canonicalUrl == canonicalUrl && it.scrollAnchor != anchor }) return this
    return map { if (it.canonicalUrl == canonicalUrl && it.scrollAnchor != anchor) it.copy(scrollAnchor = anchor) else it }
}

private val CLASSIC_ALWAYS_SETTLED: StateFlow<Boolean> = MutableStateFlow(true)

/** Whether a catalog save records the threads that left the list, and what is known about them. */
sealed interface CatalogDroppedTracking {
    /** Nothing is recorded. */
    data object Off : CatalogDroppedTracking

    /**
     * Threads that left the list are recorded; one that left within [requestedThreadCount] is recorded as deleted only
     * when it is in [probedGoneThreadIds] (a probe found it gone), every other one as still there. Turning tracking on
     * takes what the probes found, with no default: before, the store was told which were alive and took every other
     * one, never probed or probed during a 503, as deleted.
     */
    data class On(val requestedThreadCount: Int, val probedGoneThreadIds: Set<String>) : CatalogDroppedTracking
}

/** What a change of a stored draft does with its row ([ClassicStore.changeDraft]). */
sealed interface DraftChange<out T> {
    /** [row] is stored (written, or kept as it is when it is the stored row). */
    data class Store<T>(val row: T) : DraftChange<T>
    /** The draft goes. */
    data object Remove : DraftChange<Nothing>
    /** Nothing is written: the stored row stays as it is (none stays none). */
    data object Leave : DraftChange<Nothing>
}
