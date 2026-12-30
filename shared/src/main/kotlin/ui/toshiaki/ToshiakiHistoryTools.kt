package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valoser.futacha.shared.ui.leftAsTheyWere
import androidx.lifecycle.flowWithLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.CLASSIC_OWN_POST_PREFERENCE_PREFIX
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.classic.toModernThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.boards.HistoryArchiveAction
import com.valoser.futacha.shared.ui.board.boards.HistoryArchiveActionDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryExportSelectionDialog
import com.valoser.futacha.shared.ui.board.HistoryFilterSheet
import com.valoser.futacha.shared.ui.board.boards.HistoryImportErrorDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryImportLoadingDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryImportSelectionDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryImportSelectionState
import com.valoser.futacha.shared.ui.board.HistorySortOption
import com.valoser.futacha.shared.ui.board.HistoryViewSettings
import com.valoser.futacha.shared.ui.board.boards.LatestOnlyLoad
import com.valoser.futacha.shared.ui.board.applyHistoryViewSettings
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementHistoryArchiveFailureMessage
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementHistoryRefreshBusyMessage
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementHistoryRefreshFailureMessage
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementHistoryRefreshSuccessMessage
import com.valoser.futacha.shared.ui.board.buildHistoryBoardFilterOptions
import com.valoser.futacha.shared.ui.board.buildHistoryViewSummaryLabels
import com.valoser.futacha.shared.ui.board.countHistoryViewSettingsMatches
import com.valoser.futacha.shared.ui.board.boards.loadHistoryImportSelectionState
import com.valoser.futacha.shared.ui.exportAllFutachaHistoryArchive
import com.valoser.futacha.shared.ui.exportSelectedFutachaHistoryArchive
import com.valoser.futacha.shared.ui.futaber.futaberHistoryMarks
import com.valoser.futacha.shared.ui.FutachaHistoryImportPick
import com.valoser.futacha.shared.ui.importLatestFutachaHistoryArchive
import com.valoser.futacha.shared.ui.loadLatestFutachaHistoryArchivePreview
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import com.valoser.futacha.shared.util.launchAlwaysCleaning

/*
 * としあき(仮)'s history tools (feature-parity batches 4, 6 and 8), behind one switch on the control page
 * ("履歴の絞り込み・並べ替え・印", off by default) and only where the shared AppStateStore exists:
 *  - B4: filter / sort the drawer's history with ふたちゃ's sheet, and marks (落ちた / 書き込み済み / 保存済み) under a row.
 *  - B6: export / import of the history archive (ふたちゃ's own functions and dialogs). The bodies an import brings
 *        are kept for ふたちゃ (ふたばー風's offline copy reads only the auto-saved copies); としあき(仮) opens a
 *        thread from the network as before.
 *  - B8: one refresh of the shared history (ふたちゃ's HistoryRefresher).
 * With the switch off the drawer, its long-press menu and its order are exactly as before.
 */

internal const val TOSHIAKI_HISTORY_TOOLS_PREFERENCE_KEY = "controlHistoryTools"
internal const val TOSHIAKI_HISTORY_TOOLS_STORAGE_KEY = "compat.control.$TOSHIAKI_HISTORY_TOOLS_PREFERENCE_KEY"

internal const val TOSHIAKI_HISTORY_CHOICE_DELETE = "削除する"
internal const val TOSHIAKI_HISTORY_CHOICE_CLEAR = "全て削除する"
internal const val TOSHIAKI_HISTORY_CHOICE_FILTER = "絞り込み・並べ替え…"
internal const val TOSHIAKI_HISTORY_CHOICE_ARCHIVE = "履歴のエクスポート／インポート…"
internal const val TOSHIAKI_HISTORY_CHOICE_REFRESH = "履歴を一括更新"

// The store keeps 200 rows; the drawer lists the newest 100 (re-audit L19: the notice said 200 were shown).
internal const val TOSHIAKI_HISTORY_IMPORT_NOTICE =
    "としあき(仮)では履歴の一覧だけが戻り、保存した本文はふたちゃで開けます。" +
        "としあき(仮)の履歴は新しい順に200件まで保存され、ドロワーには100件まで表示されます。"

private const val TOSHIAKI_HISTORY_REFRESH_TIMEOUT_MILLIS = 60_000L
private const val TOSHIAKI_HISTORY_REFRESH_MAX_THREADS = 5
private const val TOSHIAKI_HISTORY_REFRESH_THREAD_TIMEOUT_MILLIS = 6_000L
private const val TOSHIAKI_HISTORY_FILTER_COUNT_DEBOUNCE_MS = 150L

internal fun toshiakiHistoryToolsEnabled(preferences: Map<String, String>): Boolean =
    preferences[TOSHIAKI_HISTORY_TOOLS_STORAGE_KEY] == "ON"

/** The history long-press choices: the two existing ones, then the tools when they are on. */
internal fun toshiakiHistoryContextChoices(toolsAvailable: Boolean, refreshAvailable: Boolean): List<String> =
    listOf(TOSHIAKI_HISTORY_CHOICE_DELETE, TOSHIAKI_HISTORY_CHOICE_CLEAR) + if (toolsAvailable) {
        listOfNotNull(
            TOSHIAKI_HISTORY_CHOICE_FILTER,
            TOSHIAKI_HISTORY_CHOICE_ARCHIVE,
            TOSHIAKI_HISTORY_CHOICE_REFRESH.takeIf { refreshAvailable }
        )
    } else {
        emptyList()
    }

/** This mode keeps no confirmed-alive or own-post time, so sorting by them would only put everything "missing". */
internal val TOSHIAKI_HISTORY_SORT_OPTIONS: List<HistorySortOption> = HistorySortOption.entries.filterNot {
    it == HistorySortOption.LastConfirmedAlive || it == HistorySortOption.LastSelfPost
}

/** A sort this mode does not offer (a restored state from elsewhere) falls back to the visit time. */
internal fun HistoryViewSettings.toshiakiSupported(): HistoryViewSettings =
    if (sortOption in TOSHIAKI_HISTORY_SORT_OPTIONS) this else copy(sortOption = HistorySortOption.LastVisited)

/** Tab keys with an own-post marker ("compat.ownpost.<tabKey>.<postNo>"); tab keys contain no '.'. */
internal fun toshiakiOwnPostTabKeys(preferences: Map<String, String>): Set<String> =
    preferences.keys.asSequence()
        .filter { it.startsWith(CLASSIC_OWN_POST_PREFERENCE_PREFIX) }
        .map { it.substring(CLASSIC_OWN_POST_PREFERENCE_PREFIX.length).substringBefore('.') }
        .filter(String::isNotEmpty)
        .toSet()

internal data class ToshiakiHistoryToolRow(val entry: ClassicHistoryEntry, val view: ThreadHistoryEntry)

/**
 * The history rows of this mode as the shared filter sees them. Title, board and visit time are this mode's own
 * (what the drawer shows); the state (fell off, saved copy, confirmed alive) comes from the AppState row of the same
 * thread when there is one, matched on the canonical thread URL. "Written in" is this mode's own-post marker, or the
 * AppState flag.
 */
internal fun buildCompatHistoryToolRows(
    histories: List<ClassicHistoryEntry>,
    appStateHistory: List<ThreadHistoryEntry>,
    ownPostTabKeys: Set<String>,
    /** Checked every few hundred rows, so a build whose inputs changed gives way (re-audit L13). */
    ensureActive: () -> Unit
): List<ToshiakiHistoryToolRow> {
    val sharedByUrl = HashMap<String, ThreadHistoryEntry>(appStateHistory.size)
    appStateHistory.forEach { entry ->
        entry.toCompatHistoryEntry()?.canonicalUrl?.let { url -> if (url !in sharedByUrl) sharedByUrl[url] = entry }
    }
    return histories.mapIndexed { index, entry ->
        if (index % 256 == 0) ensureActive()
        val base = entry.toModernThreadHistoryEntry() ?: ThreadHistoryEntry(
            threadId = entry.threadNo,
            boardId = entry.boardKey,
            title = entry.title,
            titleImageUrl = entry.thumbnailUrl.orEmpty(),
            boardName = entry.boardName,
            boardUrl = entry.canonicalUrl,
            lastVisitedEpochMillis = entry.lastVisitedEpochMillis,
            replyCount = entry.replyCount
        )
        val shared = sharedByUrl[entry.canonicalUrl]
        val ownPost = runCatching { compatTabKey(entry.canonicalUrl) }.getOrNull()?.let { it in ownPostTabKeys } == true
        ToshiakiHistoryToolRow(
            entry = entry,
            view = base.copy(
                isAutoRefreshDisabled = shared?.isAutoRefreshDisabled == true,
                lastConfirmedAliveEpochMillis = shared?.lastConfirmedAliveEpochMillis,
                hasAutoSave = shared?.hasAutoSave == true,
                hasSelfPost = ownPost || shared?.hasSelfPost == true,
                lastSelfPostEpochMillis = shared?.lastSelfPostEpochMillis
            )
        )
    }
}

/** The rows the settings keep, in their order. The default settings keep the drawer's own order untouched. */
internal fun applyCompatHistoryTools(
    rows: List<ToshiakiHistoryToolRow>,
    settings: HistoryViewSettings,
    ensureActive: () -> Unit
): List<ToshiakiHistoryToolRow> {
    val supported = settings.toshiakiSupported()
    if (supported.isDefault) return rows
    val byView = rows.associateBy { it.view }
    return applyHistoryViewSettings(rows.map { it.view }, supported, ensureActive).mapNotNull { byView[it] }
}

/** What the drawer shows with the tools on. */
internal class ToshiakiHistoryToolsView(
    val entries: List<ClassicHistoryEntry>,
    val marks: Map<String, String>,
    val totalCount: Int,
    val settings: HistoryViewSettings,
    val labels: List<String>
)

internal sealed interface ToshiakiHistoryToolsDialog {
    data object Filter : ToshiakiHistoryToolsDialog
    data object ArchiveChooser : ToshiakiHistoryToolsDialog
    data class ArchiveAction(val action: HistoryArchiveAction) : ToshiakiHistoryToolsDialog
    data class ExportSelection(val history: List<ThreadHistoryEntry>) : ToshiakiHistoryToolsDialog
    data class Import(val state: HistoryImportSelectionState) : ToshiakiHistoryToolsDialog
}

@Stable
internal class ToshiakiHistoryTools(
    private val appliedSettings: MutableState<HistoryViewSettings>,
    private val scope: CoroutineScope,
    /** Where an export or an import runs: it goes on when the screen or the mode is left. */
    private val lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    private val stateStore: AppStateStore
) {
    var settings: HistoryViewSettings
        get() = appliedSettings.value
        set(value) { appliedSettings.value = value.toshiakiSupported() }
    var appStateHistory by mutableStateOf<List<ThreadHistoryEntry>>(emptyList())
        internal set
    var ownPostTabKeys by mutableStateOf<Set<String>>(emptySet())
        internal set
    /**
     * The open dialog and the load it waits for (the history for the export selection, the archive preview for the import
     * selection), owned together: every change of the dialog cancels the load (see [DialogWithLoad]).
     */
    private val dialogs = com.valoser.futacha.shared.ui.board.boards.DialogWithLoad<ToshiakiHistoryToolsDialog>()
    val dialog: ToshiakiHistoryToolsDialog? get() = dialogs.shown
    fun show(dialog: ToshiakiHistoryToolsDialog) = dialogs.show(dialog)
    fun dismiss() = dialogs.dismiss()
    /** ドロワーの表と絞り込みシートの行。ドロワー・シートより長く持つ（再監査M9・M11）。 */
    internal val viewMemo = com.valoser.futacha.shared.ui.OffMainMemo<List<Any?>, ToshiakiHistoryToolsView?>()
    internal val filterRowsMemo = com.valoser.futacha.shared.ui.OffMainMemo<List<Any?>, List<ThreadHistoryEntry>>()
    var refreshing by mutableStateOf(false)
        private set
    /** The history archive's export or import running now ("エクスポート"/"インポート"), or null (L60). */
    var archiving by mutableStateOf<String?>(null)
        private set
    internal var fileSystem: FileSystem? = null
    internal var sources: com.valoser.futacha.shared.ui.HistoryArchiveSources =
        com.valoser.futacha.shared.ui.HistoryArchiveSources.of(null, null, null)
    internal var importedHistoryRepository: SavedThreadRepository? = null
    internal var historyRefresher: HistoryRefresher? = null
    internal var appVersion: String? = null
    internal var onMessage: (String) -> Unit = {}

    val refreshAvailable: Boolean get() = historyRefresher != null

    fun openFilter() = dialogs.show(ToshiakiHistoryToolsDialog.Filter)
    fun openArchive() = dialogs.show(ToshiakiHistoryToolsDialog.ArchiveChooser)

    fun exportAll() = runArchive("エクスポート") {
        exportAllFutachaHistoryArchive(stateStore, fileSystem, sources, appVersion)
    }

    /**
     * Reads the history for the selection; the dialog pressed stays while it is read. Closing it, another press or
     * turning the tools off meanwhile drops the read, so it never opens the selection afterwards.
     */
    fun openExportSelection() {
        dialogs.showAfter(
            scope = scope,
            waiting = dialogs.shown,
            load = { com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { stateStore.readHistory() } },
            result = { read ->
                read.fold(
                    onSuccess = { history -> ToshiakiHistoryToolsDialog.ExportSelection(history) },
                    onFailure = { failure ->
                        onMessage(buildBoardManagementHistoryArchiveFailureMessage("エクスポート", failure))
                        null
                    }
                )
            }
        )
    }

    fun exportSelected(entries: List<ThreadHistoryEntry>) = runArchive("エクスポート") {
        exportSelectedFutachaHistoryArchive(stateStore, fileSystem, sources, appVersion, entries)
    }

    fun importAll() = runArchive("インポート") { toshiakiHistoryImportMessage(importLatest(null)) }

    fun openImportSelection() {
        dialogs.showAfter(
            scope = scope,
            waiting = ToshiakiHistoryToolsDialog.Import(HistoryImportSelectionState.Loading),
            load = { loadHistoryImportSelectionState { loadLatestFutachaHistoryArchivePreview(stateStore, fileSystem, importPick) } },
            result = { ToshiakiHistoryToolsDialog.Import(it) }
        )
    }

    fun importSelected(snapshotIds: Set<String>) = runArchive("インポート") {
        toshiakiHistoryImportMessage(importLatest(snapshotIds))
    }

    private suspend fun importLatest(snapshotIds: Set<String>?): String = importLatestFutachaHistoryArchive(
        stateStore = stateStore,
        fileSystem = fileSystem,
        destinationRepository = importedHistoryRepository,
        selectedSnapshotIds = snapshotIds,
        // The archive the dialog showed (null for 全件).
        archiveDirectory = snapshotIds?.let { importPick.previewedArchiveDirectory }
    )

    private val importPick = FutachaHistoryImportPick()

    // One export or import at a time, told as it starts, as the refresh below is (L60: each press started one more,
    // all writing at once, and nothing was shown until one ended).
    private fun runArchive(actionLabel: String, block: suspend () -> String) {
        dialogs.dismiss()
        archiving?.let { running ->
            onMessage("履歴の${running}はすでに実行中です")
            return
        }
        archiving = actionLabel
        onMessage("履歴の${actionLabel}を開始しました")
        // The mark goes however the work ends, also when it was cancelled before it started. On lasting work: an
        // export or an import goes on when the screen or the mode is left.
        lastingWork.asScope.launchAlwaysCleaning(cleanUp = { archiving = null }) {
            val message = try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                buildBoardManagementHistoryArchiveFailureMessage(actionLabel, failure)
            } finally {
                archiving = null
            }
            if (message.isNotBlank()) onMessage(message)
        }
    }

    /**
     * One refresh of the shared (AppState) history, bounded like ふたちゃ's drawer refresh: a few threads, no
     * auto-saved copies, a timeout. The refresher writes the AppState history; the existing bridge of the host
     * (MainActivity / the iOS host) carries part of that (reply counts, titles) back into this mode's history.
     */
    fun refresh() {
        val refresher = historyRefresher ?: return
        if (refreshing) {
            onMessage(buildBoardManagementHistoryRefreshBusyMessage())
            return
        }
        refreshing = true
        scope.launchAlwaysCleaning(cleanUp = { refreshing = false }) {
            val message = try {
                val completed = withSilenceLimitOrNull(TOSHIAKI_HISTORY_REFRESH_TIMEOUT_MILLIS) {
                    refresher.refresh(
                        boardsSnapshot = stateStore.readBoards(),
                        historySnapshot = stateStore.readHistory(),
                        autoSaveBudgetMillis = 0L,
                        maxThreadsPerRun = TOSHIAKI_HISTORY_REFRESH_MAX_THREADS,
                        maxAutoSavesPerRun = 0,
                        threadFetchTimeoutMillisOverride = TOSHIAKI_HISTORY_REFRESH_THREAD_TIMEOUT_MILLIS
                    )
                }
                if (completed == null) {
                    "履歴更新がタイムアウトしました。時間をおいて再度お試しください"
                } else {
                    toshiakiHistoryRefreshResultMessage(completed)
                }
            } catch (busy: HistoryRefresher.RefreshAlreadyRunningException) {
                buildBoardManagementHistoryRefreshBusyMessage()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                buildBoardManagementHistoryRefreshFailureMessage(failure)
            }
            onMessage(message)
        }
    }
}

internal fun toshiakiHistoryImportMessage(message: String): String =
    if (message.startsWith("履歴アーカイブを読み込みました")) "$message\n\n$TOSHIAKI_HISTORY_IMPORT_NOTICE" else message

internal fun toshiakiHistoryRefreshResultMessage(result: HistoryRefresher.RefreshResult): String =
    buildBoardManagementHistoryRefreshSuccessMessage() + result.leftAsTheyWere?.let { "（$it）" }.orEmpty()

/**
 * The tools, or null when they are off or there is no shared store. The filter is kept for the session
 * (rememberSaveable), not stored.
 */
@Composable
internal fun rememberCompatHistoryTools(
    stateStore: AppStateStore?,
    preferences: Map<String, String>,
    fileSystem: FileSystem?,
    sources: com.valoser.futacha.shared.ui.HistoryArchiveSources,
    importedHistoryRepository: SavedThreadRepository?,
    historyRefresher: HistoryRefresher?,
    appVersion: String,
    onMessage: (String) -> Unit
): ToshiakiHistoryTools? {
    val applied = rememberSaveable(stateSaver = HistoryViewSettings.Saver) { mutableStateOf(HistoryViewSettings.Default) }
    val scope = rememberCoroutineScope()
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val enabled = stateStore != null && toshiakiHistoryToolsEnabled(preferences)
    val tools = remember(stateStore, applied, scope, lastingWork) {
        stateStore?.let { ToshiakiHistoryTools(applied, scope, lastingWork, it) }
    }
    val ownPostTabKeys = remember(preferences) { toshiakiOwnPostTabKeys(preferences) }
    SideEffect {
        tools?.apply {
            this.ownPostTabKeys = ownPostTabKeys
            this.fileSystem = fileSystem
            this.sources = sources
            this.importedHistoryRepository = importedHistoryRepository
            this.historyRefresher = historyRefresher
            this.appVersion = appVersion
            this.onMessage = onMessage
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(tools, enabled) {
        val store = stateStore
        if (tools == null || store == null || !enabled) return@LaunchedEffect
        // Copied only while the app is started; the newest comes again on the return.
        store.history.flowWithLifecycle(lifecycle).collect { tools.appStateHistory = it }
    }
    LaunchedEffect(enabled) {
        // Turned off: nothing of it stays open and no load it waited for opens a dialog later; the drawer is back to its
        // own order.
        if (!enabled) tools?.dismiss()
    }
    return tools?.takeIf { enabled }
}

/** The drawer's view of [histories] (already de-duplicated) with the tools. */
@Composable
internal fun rememberCompatHistoryToolsView(
    tools: ToshiakiHistoryTools,
    histories: List<ClassicHistoryEntry>
): ToshiakiHistoryToolsView? {
    val settings = tools.settings
    val appStateHistory = tools.appStateHistory
    val ownPostTabKeys = tools.ownPostTabKeys
    // Made on the parsing dispatcher and kept in [tools] with what it was made from (re-audit M9/M11: the first one was
    // made in composition each time the drawer was composed again, and going back to the first filter kept the result of
    // a filter in between). Until a new one is ready the last stays.
    val key = listOf(
        com.valoser.futacha.shared.ui.SameInstance(histories), com.valoser.futacha.shared.ui.SameInstance(appStateHistory),
        com.valoser.futacha.shared.ui.SameInstance(ownPostTabKeys), settings
    )
    return com.valoser.futacha.shared.ui.rememberOffMain<List<Any?>, ToshiakiHistoryToolsView?>(tools.viewMemo, key, null) { _, ensureActive ->
        buildCompatHistoryToolsView(histories, appStateHistory, ownPostTabKeys, settings, ensureActive)
    }
}

/** The drawer's view of [histories] with the tools (rows matched to the AppState history, filtered and sorted). */
internal fun buildCompatHistoryToolsView(
    histories: List<ClassicHistoryEntry>,
    appStateHistory: List<ThreadHistoryEntry>,
    ownPostTabKeys: Set<String>,
    settings: HistoryViewSettings,
    ensureActive: () -> Unit
): ToshiakiHistoryToolsView {
    val rows = buildCompatHistoryToolRows(histories, appStateHistory, ownPostTabKeys, ensureActive)
    ensureActive()
    val shown = applyCompatHistoryTools(rows, settings, ensureActive)
    return ToshiakiHistoryToolsView(
        entries = shown.map { it.entry },
        marks = rows.associate { it.entry.canonicalUrl to futaberHistoryMarks(it.view) }.filterValues(String::isNotEmpty),
        totalCount = rows.size,
        settings = settings.toshiakiSupported(),
        labels = buildHistoryViewSummaryLabels(settings.toshiakiSupported(), buildHistoryBoardFilterOptions(rows.map { it.view }, ensureActive))
    )
}

/** The tools' dialogs, drawn once at the app level (the drawer can be composed twice during the edge preview). */
@Composable
internal fun ToshiakiHistoryToolsHost(
    tools: ToshiakiHistoryTools,
    histories: List<ClassicHistoryEntry>
) {
    when (val dialog = tools.dialog) {
        null -> Unit
        ToshiakiHistoryToolsDialog.Filter -> {
            // Up to 20,000 rows: made off the main thread and kept in [tools] (re-audit M9).
            val appStateHistory = tools.appStateHistory
            val ownPostTabKeys = tools.ownPostTabKeys
            val rows = com.valoser.futacha.shared.ui.rememberOffMain(
                tools.filterRowsMemo,
                listOf(
                    com.valoser.futacha.shared.ui.SameInstance(histories), com.valoser.futacha.shared.ui.SameInstance(appStateHistory),
                    com.valoser.futacha.shared.ui.SameInstance(ownPostTabKeys)
                ),
                emptyList()
            ) { _, ensureActive ->
                buildCompatHistoryToolRows(toshiakiDistinctHistory(histories), appStateHistory, ownPostTabKeys, ensureActive).map { it.view }
            }
            var draft by remember { mutableStateOf(tools.settings) }
            val filteredCount by produceState<Int?>(null, rows, draft) {
                delay(TOSHIAKI_HISTORY_FILTER_COUNT_DEBOUNCE_MS)
                value = com.valoser.futacha.shared.ui.replaceableWork { ensureActive -> countHistoryViewSettingsMatches(rows, draft.toshiakiSupported(), ensureActive) }
            }
            HistoryFilterSheet(
                totalCount = rows.size,
                filteredCount = filteredCount,
                settings = draft,
                boardOptions = remember(rows) { buildHistoryBoardFilterOptions(rows) {} },
                onSettingsChanged = { draft = it },
                onReset = { draft = HistoryViewSettings.Default },
                onApply = {
                    tools.settings = draft
                    tools.dismiss()
                },
                onDismiss = { tools.dismiss() },
                sortOptions = TOSHIAKI_HISTORY_SORT_OPTIONS
            )
        }
        ToshiakiHistoryToolsDialog.ArchiveChooser -> ToshiakiHistoryArchiveChooserDialog(
            onExport = { tools.show(ToshiakiHistoryToolsDialog.ArchiveAction(HistoryArchiveAction.Export)) },
            onImport = { tools.show(ToshiakiHistoryToolsDialog.ArchiveAction(HistoryArchiveAction.Import)) },
            onDismiss = { tools.dismiss() }
        )
        is ToshiakiHistoryToolsDialog.ArchiveAction -> HistoryArchiveActionDialog(
            action = dialog.action,
            onDismiss = { tools.dismiss() },
            onAllClick = { if (dialog.action == HistoryArchiveAction.Export) tools.exportAll() else tools.importAll() },
            // Clearing the whole history from here is not offered: the drawer's own "全て削除する" does that.
            onExportThenClearClick = null,
            onSelectedClick = {
                if (dialog.action == HistoryArchiveAction.Export) tools.openExportSelection() else tools.openImportSelection()
            }
        )
        is ToshiakiHistoryToolsDialog.ExportSelection -> HistoryExportSelectionDialog(
            history = dialog.history,
            onDismiss = { tools.dismiss() },
            onExport = { selected -> tools.exportSelected(selected) }
        )
        is ToshiakiHistoryToolsDialog.Import -> when (val state = dialog.state) {
            HistoryImportSelectionState.Hidden -> Unit
            HistoryImportSelectionState.Loading -> HistoryImportLoadingDialog(onDismiss = {
                // Closing the loading dialog abandons the load, so a late preview never reopens it.
                tools.dismiss()
            })
            is HistoryImportSelectionState.Error -> HistoryImportErrorDialog(
                message = state.message,
                onDismiss = { tools.dismiss() }
            )
            is HistoryImportSelectionState.Ready -> HistoryImportSelectionDialog(
                preview = state.preview,
                onDismiss = { tools.dismiss() },
                onImport = { ids -> tools.importSelected(ids) }
            )
        }
    }
}

private fun toshiakiDistinctHistory(histories: List<ClassicHistoryEntry>): List<ClassicHistoryEntry> =
    histories.distinctBy { it.canonicalUrl }

@Composable
private fun ToshiakiHistoryArchiveChooserDialog(
    onExport: () -> Unit,
    onImport: () -> Unit,
    onDismiss: () -> Unit
) {
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("compat-history-archive-chooser"),
        title = { Text("履歴のエクスポート／インポート") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ふたちゃと同じ履歴アーカイブを書き出し・読み込みます。")
                Text(TOSHIAKI_HISTORY_IMPORT_NOTICE)
                TextButton(onClick = onExport, modifier = Modifier.testTag("compat-history-archive-export")) {
                    Text("エクスポート…")
                }
                TextButton(onClick = onImport, modifier = Modifier.testTag("compat-history-archive-import")) {
                    Text("インポート…")
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
    ) }
}

/** The banner of active settings, or the "nothing matches" line, above the drawer's history rows. */
internal fun androidx.compose.foundation.lazy.LazyListScope.toshiakiHistoryToolsHeaderItems(
    view: ToshiakiHistoryToolsView,
    onReset: () -> Unit
) {
    if (view.settings.isDefault) return
    item(key = "compat-history-tools-banner") {
        ToshiakiHistoryToolsColors {
            androidx.compose.foundation.layout.Box(
                Modifier.padding(horizontal = 6.dp, vertical = 4.dp).testTag("compat-history-tools-banner")
            ) {
                com.valoser.futacha.shared.ui.board.HistoryActiveSettingsBanner(
                    visibleCount = view.entries.size,
                    totalCount = view.totalCount,
                    labels = view.labels,
                    onReset = onReset
                )
            }
        }
    }
    if (view.entries.isEmpty() && view.totalCount > 0) {
        item(key = "compat-history-tools-empty") {
            ToshiakiHistoryToolsColors {
                com.valoser.futacha.shared.ui.board.HistoryEmptyFilterResult(onReset = onReset)
            }
        }
    }
}

/** The shared banner reads secondaryContainer, which this mode's scheme leaves at Material's default (purple). */
@Composable
private fun ToshiakiHistoryToolsColors(content: @Composable () -> Unit) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    androidx.compose.material3.MaterialTheme(
        colorScheme = scheme.copy(
            secondaryContainer = scheme.surfaceVariant,
            onSecondaryContainer = scheme.onSurfaceVariant
        ),
        typography = androidx.compose.material3.MaterialTheme.typography,
        content = content
    )
}

/** The marks under a history row: small text in this mode's secondary text colour. */
@Composable
internal fun ToshiakiHistoryMarksLine(canonicalUrl: String, marks: String) {
    Text(
        marks,
        modifier = Modifier
            .padding(start = (TOSHIAKI_REFERENCE_DRAWER_THREAD_THUMBNAIL_DP + 10).dp, end = 5.dp, bottom = 2.dp)
            .testTag("compat-drawer-history-marks-$canonicalUrl"),
        maxLines = 1,
        fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp),
        color = LocalCompatibilityPalette.current.uiSecondaryText
    )
}

/** The confirmation of the drawer's "全て削除する" (L61): how many rows, and what else goes with a shared history. */
internal fun toshiakiHistoryClearConfirmation(count: Int, reachesEveryMode: Boolean): String = buildString {
    append("この履歴${count}件をすべて削除します。")
    if (reachesEveryMode) {
        append("\n履歴はふたちゃ・ふたばー風・ふたったー風と共有なので、そちらの履歴からも消えます。")
        append("自分の書き込みの記録と、自動保存したコピーも消えます。")
    }
    append("\n取り消せません。")
}
