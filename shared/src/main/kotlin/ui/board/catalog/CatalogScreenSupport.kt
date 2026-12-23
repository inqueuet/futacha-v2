package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.util.restoredText
import com.valoser.futacha.shared.util.boundedSavedText
import com.valoser.futacha.shared.util.restoredSecretText
import com.valoser.futacha.shared.util.secretSavedText
import com.valoser.futacha.shared.util.boundedListSaver
import com.valoser.futacha.shared.util.BoundedSaver
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material.icons.rounded.WatchLater
import com.valoser.futacha.shared.model.CatalogNavEntryConfig
import com.valoser.futacha.shared.model.CatalogNavEntryId
import com.valoser.futacha.shared.model.CatalogNavEntryPlacement
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.normalizeCatalogNavEntries
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.ArchiveSearchScope
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.network.offersOtherArchives
import kotlinx.coroutines.Job
import com.valoser.futacha.shared.ui.board.buildPostingAwareFailureMessage
import com.valoser.futacha.shared.ui.board.normalizeDeleteKeyForSubmit
import com.valoser.futacha.shared.ui.board.resolveDeleteKeyAutofill
import com.valoser.futacha.shared.ui.board.CreateThreadDraft

internal sealed interface CatalogUiState {
    data object Loading : CatalogUiState
    /**
     * [partial]: a step of a list still being made (the board's own catalog shown while the watch-word sources are
     * fetched). It is shown, but not kept as the catalog's history (re-audit M32).
     * [loadedFor]: the order the list was loaded in. Right after the order changes, the screen still holds the earlier
     * order's list for a moment: what keeps or saves a list for the order now chosen takes only one loaded for it.
     */
    data class Success(val content: CatalogPageContent, val loadedFor: CatalogMode, val partial: Boolean = false) : CatalogUiState
    data class Error(val message: String = "カタログを読み込めませんでした") : CatalogUiState
}

/**
 * The list [state] holds that may be kept and saved as the history of [mode], or null. A step of a list still being made
 * is not kept: the reply marks (+N) stay and the history gets the finished list only (re-audit M32: each step was saved,
 * so the finished list compared with a step and lost its marks). Nor is a list loaded in another order: right after the
 * order changes the screen still holds the earlier order's list, which would be saved as the new order's history.
 */
internal fun catalogHistoryListFor(state: CatalogUiState, mode: CatalogMode): CatalogUiState.Success? {
    val success = state as? CatalogUiState.Success ?: return null
    if (success.partial) return null
    return success.takeIf { it.loadedFor == mode }
}

internal sealed interface ArchiveSearchState {
    data object Idle : ArchiveSearchState
    data object Loading : ArchiveSearchState
    /** [note] says which places did not answer (more may be there); null when every place answered. */
    data class Success(val items: List<ArchiveSearchItem>, val note: String?) : ArchiveSearchState
    data class Error(val message: String) : ArchiveSearchState
}

private val pastSearchAllSourcesJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

/** The futacha sheet's search of every place, or null where it is not offered (no client, no words, an あいもげ board). */
internal fun pastSearchAllSourcesOf(
    client: com.valoser.futacha.shared.network.http.FutachaHttp?,
    query: String,
    scope: com.valoser.futacha.shared.network.ArchiveSearchScope?,
): (suspend () -> com.valoser.futacha.shared.network.ArchiveSearchAnswer)? =
    if (client == null || query.isBlank() || !scope.offersOtherArchives()) null
    else ({
        com.valoser.futacha.shared.network.searchPastThreads(
            client, pastSearchAllSourcesJson, query, scope, com.valoser.futacha.shared.network.ArchiveSources.All
        )
    })

/** The sheet's state for a past-log answer, through the table every mode shares. */
internal fun catalogArchiveSearchStateOf(answer: com.valoser.futacha.shared.network.ArchiveSearchAnswer): ArchiveSearchState =
    when (val shown = com.valoser.futacha.shared.ui.board.pastThreadSearchShown(answer)) {
        is com.valoser.futacha.shared.ui.board.PastThreadSearchShown.Rows -> ArchiveSearchState.Success(shown.items, shown.note)
        com.valoser.futacha.shared.ui.board.PastThreadSearchShown.NoneFound -> ArchiveSearchState.Success(emptyList(), null)
        is com.valoser.futacha.shared.ui.board.PastThreadSearchShown.Retry -> ArchiveSearchState.Error(shown.message)
    }

internal const val DEFAULT_CATALOG_GRID_COLUMNS = 5

internal const val MIN_CATALOG_GRID_COLUMNS = 2

internal const val MAX_CATALOG_GRID_COLUMNS = 12

/**
 * The columns a grid draws. The MIX takes the column count of the mode it is opened from, whose own range is wider
 * (としあき(仮) up to 16, ふたったー風 1 to 20), so it is kept in that range; ふたちゃ's catalog keeps 2..8.
 */
internal fun catalogGridColumnsShown(columns: Int, mix: Boolean): Int =
    if (mix) columns.coerceIn(1, 20) else columns.coerceIn(MIN_CATALOG_GRID_COLUMNS, MAX_CATALOG_GRID_COLUMNS)

// Covers both bounded network attempts and their retry delay. The previous
// 20-second UI timeout cancelled HttpBoardApi before its first 35-second
// attempt (and therefore before its retry) could complete.
internal const val CATALOG_LOAD_TIMEOUT_MS = 75_000L

internal fun nextCatalogRequestGeneration(currentGeneration: Long): Long {
    return currentGeneration + 1L
}

internal fun shouldApplyCatalogRequestResult(
    isActive: Boolean,
    currentGeneration: Long,
    requestGeneration: Long
): Boolean {
    return isActive && currentGeneration == requestGeneration
}

internal fun shouldFinalizeCatalogRefresh(
    isSameRunningJob: Boolean,
    currentGeneration: Long,
    requestGeneration: Long
): Boolean {
    return isSameRunningJob && currentGeneration == requestGeneration
}

internal fun buildCatalogRefreshFailureMessage(): String {
    return "更新に失敗しました"
}

internal enum class CatalogRefreshAvailability {
    Busy,
    Ready
}

internal fun resolveCatalogRefreshAvailability(
    isRefreshing: Boolean
): CatalogRefreshAvailability {
    return if (isRefreshing) {
        CatalogRefreshAvailability.Busy
    } else {
        CatalogRefreshAvailability.Ready
    }
}

internal fun canSubmitCreateThread(title: String, comment: String): Boolean {
    return title.isNotBlank() || comment.isNotBlank()
}

internal fun buildCreateThreadBoardMissingMessage(): String {
    return "板が選択されていません"
}

internal fun buildCreateThreadSuccessMessage(threadId: String?): String {
    return if (threadId.isNullOrBlank()) {
        "スレッドを作成しました。カタログ更新で確認してください"
    } else {
        "スレッドを作成しました (ID: $threadId)"
    }
}

internal fun buildCreateThreadFailureMessage(error: Throwable): String =
    if (error is com.valoser.futacha.shared.ui.board.FutachaPostNotSentException) error.message.orEmpty()
    else com.valoser.futacha.shared.ui.board.postFailureMessage(error) {
        buildPostingAwareFailureMessage(failurePrefix = "スレッド作成に失敗しました", error = it, fallbackDetail = "不明なエラー")
    }

internal fun buildCatalogExternalAppUrl(boardUrl: String, mode: CatalogMode): String {
    val resolvedMode = if (mode == CatalogMode.WatchWords) {
        CatalogMode.Catalog
    } else {
        mode
    }
    return BoardUrlResolver.resolveCatalogUrl(boardUrl, resolvedMode)
}

internal fun buildCatalogLoadErrorMessage(error: Throwable): String {
    val message = error.message
    return when {
        // OkHttp's own texts since Ktor went (10-9): "Read timed out", "Connect timed out", "failed to connect … after Nms".
        message?.contains("timeout", ignoreCase = true) == true || message?.contains("timed out", ignoreCase = true) == true ||
            error is java.net.SocketTimeoutException -> "タイムアウト: サーバーが応答しません"
        message?.contains("404") == true -> "板が見つかりません (404)"
        message?.contains("500") == true -> "サーバーエラー (500)"
        message?.contains("HTTP error") == true -> "ネットワークエラー: $message"
        message?.contains("exceeds maximum") == true -> "データサイズが大きすぎます"
        else -> "カタログを読み込めませんでした: ${message ?: "不明なエラー"}"
    }
}

internal fun saveCreateThreadDraft(draft: CreateThreadDraft): List<Any?> {
    val texts = listOf(draft.name, draft.email, draft.title, draft.comment).map(::boundedSavedText)
    return texts + secretSavedText(draft.password)
}

internal fun restoreCreateThreadDraft(saved: List<Any?>): CreateThreadDraft {
    return CreateThreadDraft(
        name = restoredText(saved.getOrNull(0)) ?: "",
        email = restoredText(saved.getOrNull(1)) ?: "",
        title = restoredText(saved.getOrNull(2)) ?: "",
        comment = restoredText(saved.getOrNull(3)) ?: "",
        password = restoredSecretText(saved.getOrNull(4)) ?: ""
    )
}

internal val CreateThreadDraftSaver: BoundedSaver<CreateThreadDraft> = boundedListSaver(
    save = { draft -> saveCreateThreadDraft(draft) },
    restore = ::restoreCreateThreadDraft
)

internal fun emptyCreateThreadDraft(): CreateThreadDraft = CreateThreadDraft()

internal fun updateCreateThreadDraftName(draft: CreateThreadDraft, value: String): CreateThreadDraft {
    return draft.copy(name = value)
}

internal fun updateCreateThreadDraftEmail(draft: CreateThreadDraft, value: String): CreateThreadDraft {
    return draft.copy(email = value)
}

internal fun updateCreateThreadDraftTitle(draft: CreateThreadDraft, value: String): CreateThreadDraft {
    return draft.copy(title = value)
}

internal fun updateCreateThreadDraftComment(draft: CreateThreadDraft, value: String): CreateThreadDraft {
    return draft.copy(comment = value)
}

internal fun updateCreateThreadDraftPassword(draft: CreateThreadDraft, value: String): CreateThreadDraft {
    return draft.copy(password = value)
}

internal fun resolveCreateThreadDialogOpenPassword(
    currentPassword: String,
    lastUsedDeleteKey: String
): String {
    return resolveDeleteKeyAutofill(currentPassword, lastUsedDeleteKey)
}

/**
 * The delete key to fill into the open スレ立て dialog when the saved default arrives after the dialog opened (the
 * preference collector starts empty, so a dialog opened right after the screen appears got no key and its 送信 stayed
 * disabled). Null when nothing should change: the dialog is closed, a key is already there, or there is no default.
 */
internal fun lateCreateThreadDeleteKeyAutofill(
    dialogVisible: Boolean,
    currentPassword: String,
    lastUsedDeleteKey: String
): String? = if (dialogVisible && currentPassword.isBlank() && lastUsedDeleteKey.isNotBlank()) lastUsedDeleteKey else null

internal fun normalizeCreateThreadPasswordForSubmit(password: String): String {
    return normalizeDeleteKeyForSubmit(password)
}

internal data class CatalogPastSearchRuntimeState(
    val state: ArchiveSearchState = ArchiveSearchState.Idle,
    val job: Job? = null,
    val generation: Long = 0L,
    val lastArchiveSearchScope: ArchiveSearchScope? = null
)

internal fun resetCatalogPastSearchRuntimeState(
    scope: ArchiveSearchScope?
): CatalogPastSearchRuntimeState {
    return CatalogPastSearchRuntimeState(lastArchiveSearchScope = scope)
}

internal data class WatchWordMutationState(
    val updatedWords: List<String>,
    val message: String,
    val shouldPersist: Boolean
)

internal data class CatalogNgMutationState(
    val updatedWords: List<String>,
    val message: String,
    val shouldPersist: Boolean
)

internal data class CatalogNgFilterToggleState(
    val isEnabled: Boolean,
    val message: String
)

internal data class CatalogNgManagementSheetState(
    val ngHeaders: List<String>,
    val ngWords: List<String>,
    val ngFilteringEnabled: Boolean,
    val includeHeaderSection: Boolean
)

internal fun addWatchWord(
    existingWords: List<String>,
    input: String
): WatchWordMutationState {
    val trimmed = input.trim()
    return when {
        trimmed.isEmpty() -> WatchWordMutationState(
            updatedWords = existingWords,
            message = "監視ワードを入力してください",
            shouldPersist = false
        )
        existingWords.any { it.equals(trimmed, ignoreCase = true) } -> WatchWordMutationState(
            updatedWords = existingWords,
            message = "そのワードはすでに登録されています",
            shouldPersist = false
        )
        else -> WatchWordMutationState(
            updatedWords = existingWords + trimmed,
            message = "監視ワードを追加しました",
            shouldPersist = true
        )
    }
}

internal fun removeWatchWord(
    existingWords: List<String>,
    entry: String
): WatchWordMutationState {
    return WatchWordMutationState(
        updatedWords = existingWords.filterNot { it == entry },
        message = "監視ワードを削除しました",
        shouldPersist = true
    )
}

internal fun addCatalogNgWord(
    existingWords: List<String>,
    input: String
): CatalogNgMutationState {
    val trimmed = input.trim()
    return when {
        trimmed.isEmpty() -> CatalogNgMutationState(
            updatedWords = existingWords,
            message = "NGワードに含める文字を入力してください",
            shouldPersist = false
        )
        existingWords.any { it.equals(trimmed, ignoreCase = true) } -> CatalogNgMutationState(
            updatedWords = existingWords,
            message = "そのNGワードはすでに登録されています",
            shouldPersist = false
        )
        else -> CatalogNgMutationState(
            updatedWords = existingWords + trimmed,
            message = "NGワードを追加しました",
            shouldPersist = true
        )
    }
}

internal fun removeCatalogNgWord(
    existingWords: List<String>,
    entry: String
): CatalogNgMutationState {
    return CatalogNgMutationState(
        updatedWords = existingWords.filterNot { it == entry },
        message = "NGワードを削除しました",
        shouldPersist = true
    )
}

internal fun toggleCatalogNgFiltering(
    currentEnabled: Boolean
): CatalogNgFilterToggleState {
    val nextEnabled = !currentEnabled
    return CatalogNgFilterToggleState(
        isEnabled = nextEnabled,
        message = if (nextEnabled) "NG表示を有効にしました" else "NG表示を無効にしました"
    )
}

internal fun resolveCatalogNgManagementSheetState(
    ngWords: List<String>,
    ngFilteringEnabled: Boolean
): CatalogNgManagementSheetState {
    return CatalogNgManagementSheetState(
        ngHeaders = emptyList(),
        ngWords = ngWords,
        ngFilteringEnabled = ngFilteringEnabled,
        includeHeaderSection = false
    )
}

internal enum class CatalogBackAction {
    CloseDrawer,
    ExitSearch,
    NavigateBack
}

internal fun resolveCatalogBackAction(
    isDrawerOpen: Boolean,
    isSearchActive: Boolean
): CatalogBackAction {
    return when {
        isDrawerOpen -> CatalogBackAction.CloseDrawer
        isSearchActive -> CatalogBackAction.ExitSearch
        else -> CatalogBackAction.NavigateBack
    }
}

internal data class CatalogSettingsActionState(
    val closeSettingsMenu: Boolean = true,
    val scrollToTop: Boolean = false,
    val showDisplayStyleDialog: Boolean = false,
    val showNgManagement: Boolean = false,
    val showWatchWords: Boolean = false,
    val openExternalApp: Boolean = false,
    val togglePrivacy: Boolean = false
)

internal fun resolveCatalogSettingsActionState(
    menuItem: CatalogSettingsMenuItem
): CatalogSettingsActionState {
    return when (menuItem) {
        CatalogSettingsMenuItem.ScrollToTop -> CatalogSettingsActionState(scrollToTop = true)
        CatalogSettingsMenuItem.DisplayStyle -> CatalogSettingsActionState(showDisplayStyleDialog = true)
        CatalogSettingsMenuItem.NgManagement -> CatalogSettingsActionState(showNgManagement = true)
        CatalogSettingsMenuItem.WatchWords -> CatalogSettingsActionState(showWatchWords = true)
        CatalogSettingsMenuItem.ExternalApp -> CatalogSettingsActionState(openExternalApp = true)
        CatalogSettingsMenuItem.Privacy -> CatalogSettingsActionState(togglePrivacy = true)
    }
}

internal data class CatalogNavEntryMeta(
    val label: String,
    val icon: ImageVector
)

internal fun CatalogNavEntryId.toMeta(): CatalogNavEntryMeta {
    return when (this) {
        CatalogNavEntryId.CreateThread -> CatalogNavEntryMeta("スレッド作成", Icons.Rounded.Add)
        CatalogNavEntryId.ScrollToTop -> CatalogNavEntryMeta("一番上に行く", Icons.Rounded.VerticalAlignTop)
        CatalogNavEntryId.RefreshCatalog -> CatalogNavEntryMeta("カタログ更新", Icons.Rounded.Refresh)
        CatalogNavEntryId.PastThreadSearch -> CatalogNavEntryMeta("過去スレ検索", Icons.Rounded.History)
        CatalogNavEntryId.Mode -> CatalogNavEntryMeta("モード", Icons.AutoMirrored.Rounded.Sort)
        CatalogNavEntryId.Settings -> CatalogNavEntryMeta("設定", Icons.Rounded.Settings)
    }
}

internal fun resolveCatalogNavBarEntries(menuEntries: List<CatalogNavEntryConfig>): List<CatalogNavEntryConfig> {
    return normalizeCatalogNavEntries(menuEntries)
        .filter { it.placement == CatalogNavEntryPlacement.BAR }
        .sortedWith(compareBy<CatalogNavEntryConfig> { it.order }.thenBy { it.id.defaultOrder })
}

internal enum class CatalogMenuAction(val label: String) {
    Settings("設定")
}

internal enum class CatalogSettingsMenuItem(
    val label: String,
    val icon: ImageVector,
    val description: String?
) {
    WatchWords("監視ワード", Icons.Rounded.WatchLater, "監視中のワードを編集"),
    NgManagement("NG管理", Icons.Rounded.Block, "NGワードとIDを管理"),
    ExternalApp("外部アプリ", Icons.AutoMirrored.Rounded.OpenInNew, "外部アプリ連携を設定"),
    DisplayStyle("表示の切り替え", Icons.Rounded.ViewModule, "カタログ表示方法を変更"),
    ScrollToTop("一番上に行く", Icons.Rounded.VerticalAlignTop, "グリッドの先頭へ移動"),
    Privacy("プライバシー", Icons.Rounded.Lock, "プライバシー設定を確認")
}
