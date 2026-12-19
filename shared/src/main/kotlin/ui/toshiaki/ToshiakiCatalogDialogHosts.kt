@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.classic.replaceNgRuleMerging
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogLayout
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.classicCatalogBulkDeleteIds
import com.valoser.futacha.shared.classic.classicCatalogManagementRules
import com.valoser.futacha.shared.classic.ClassicImageNgSource
import com.valoser.futacha.shared.classic.classicImageNgKinds
import com.valoser.futacha.shared.classic.classicImageNgManagementRules
import com.valoser.futacha.shared.classic.ClassicOtherMenuItem
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.classicToolbarKeysOutOfMenu
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.classic.classicCatalogOtherMenu
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.util.StateRef
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun ToshiakiCatalogOtherMenuHost(
    catalogDialogs: ToshiakiCatalogDialogState,
    board: ClassicBoard,
    canUndoClose: Boolean,
    catalogGridState: LazyGridState,
    catalogLayout: ClassicCatalogLayout,
    catalogListState: LazyListState,
    catalogNgEnabled: Boolean,
    catalogPrivacyEnabled: Boolean,
    launchCatalogStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    catalogLoad: ToshiakiCatalogLoadState,
    managedNgKindRef: StateRef<ClassicNgKind?>,
    onCheckUpdates: () -> Unit,
    onOpenCommonNg: (() -> Unit)?,
    onOpenWatcher: () -> Unit,
    onUndoClose: () -> Unit,
    openUrl: (String) -> Unit,
    otherMenuRouteRef: StateRef<ClassicOtherMenuRoute?>,
    persistPreferenceFn: (ClassicCatalogPreference, Boolean) -> Unit,
    preferences: Map<String, String>,
    scope: CoroutineScope,
    serverSearchAvailable: Boolean,
    store: ClassicStore,
    toolbarItemsRef: StateRef<List<ClassicToolbarItem>>,
    transientMessageRef: StateRef<String?>,
) {
    var archiveSearchOpen by catalogDialogs.archiveSearchOpenState
    var cacheSearchOpen by catalogDialogs.cacheSearchOpenState
    var layoutSwitchGeneration by catalogLoad.layoutSwitchGenerationState
    var layoutSwitchLoading by catalogLoad.layoutSwitchLoadingState
    var managedNgKind by managedNgKindRef
    var otherMenuRoute by otherMenuRouteRef
    var preference by catalogLoad.preferenceState
    var serverSearchOpen by catalogDialogs.serverSearchOpenState
    var toolbarItems by toolbarItemsRef
    var transientMessage by transientMessageRef
    fun launchCatalogStoreSafely(operation: String, userMessage: String = " ", block: suspend () -> Unit): Unit = launchCatalogStoreSafelyFn(operation, userMessage, block)
    fun persistPreference(next: ClassicCatalogPreference, reload: Boolean = false): Unit = persistPreferenceFn(next, reload)
    otherMenuRoute?.let { route ->
        val menuItems = classicCatalogOtherMenu(
            route = route,
            ngEnabled = catalogNgEnabled,
            replyPriorityEnabled = preference.replyPriorityEnabled,
            showNonPriority = preference.showNonPriority,
            canUndoClose = canUndoClose,
            cacheEnabled = preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON",
            activeToolbarKeys = classicToolbarKeysOutOfMenu(toolbarItems),
            commonNgEnabled = onOpenCommonNg != null
        ).let { items ->
            if (route == ClassicOtherMenuRoute.CATALOG_ROOT && serverSearchAvailable)
                items + com.valoser.futacha.shared.classic.ClassicOtherMenuItem("server_search", com.valoser.futacha.shared.network.serverPostSearchTitle(board.originalUrl).orEmpty()) else items
        }
        ToshiakiHierarchicalOtherMenuDialog(
            route = route,
            items = menuItems,
            onDismiss = { otherMenuRoute = null },
            onItem = { menuItem ->
                menuItem.childRoute?.let { child ->
                    otherMenuRoute = child
                    return@ToshiakiHierarchicalOtherMenuDialog
                }
                otherMenuRoute = null
                when (menuItem.key) {
                    "watch_words" -> {
                        managedNgKind = ClassicNgKind.CATALOG_EXTRACT
                    }
                    "watcher" -> onOpenWatcher()
                    "server_search" -> serverSearchOpen = true
                    "cache" -> cacheSearchOpen = true
                    "archive" -> archiveSearchOpen = true
                    // reference app opens the board catalog endpoint, not the
                    // board directory.  In particular, a plain board URL
                    // would leave the user on the site's default page and
                    // loses the reference app's `mode=cat` behavior.
                    "external" -> runCatching {
                        BoardUrlResolver.resolveCatalogUrl(board.originalUrl, CatalogMode.Catalog)
                    }.onSuccess(openUrl).onFailure { openUrl(board.originalUrl) }
                    "display" -> {
                        layoutSwitchLoading = true
                        layoutSwitchGeneration++
                        val nextLayout = if (catalogLayout == ClassicCatalogLayout.GRID) {
                            ClassicCatalogLayout.LIST
                        } else {
                            ClassicCatalogLayout.GRID
                        }
                        val nextPreference = preference.copy(layout = nextLayout)
                        preference = nextPreference
                        launchCatalogStoreSafely("catalog layout persistence") {
                            store.savePreference(
                                TOSHIAKI_CATALOG_VIEW_MODE_STORAGE_KEY,
                                toshiakiCatalogLayoutStorageValue(nextLayout)
                            )
                            // Keep the former board-local value as a downgrade/migration fallback.
                            store.saveCatalogPreference(nextPreference)
                        }
                    }
                    "top" -> scope.launch {
                        if (catalogLayout == ClassicCatalogLayout.GRID) catalogGridState.scrollToItem(0)
                        else catalogListState.scrollToItem(0)
                    }
                    "privacy" -> launchCatalogStoreSafely("catalog privacy persistence") {
                        store.savePreference(TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY, if (catalogPrivacyEnabled) "OFF" else "ON")
                    }
                    "bypass" -> {
                        val enabled = preferences[TOSHIAKI_CACHE_ENABLED_KEY] == "ON"
                        val toggle = nextCompatCacheToggle(enabled)
                        launchCatalogStoreSafely("catalog cache preference persistence") {
                            store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, toggle.storedValue)
                            transientMessage = toggle.message
                        }
                    }
                    "check" -> {
                        transientMessage = "開いているスレの更新を確認しています"
                        onCheckUpdates()
                    }
                    "undo" -> onUndoClose()
                    "ng_ignore" -> managedNgKind = ClassicNgKind.CATALOG_IGNORE
                    "ng_refuse" -> managedNgKind = ClassicNgKind.CATALOG_REFUSE
                    "ng_image" -> managedNgKind = ClassicNgKind.CATALOG_IMAGE
                    TOSHIAKI_COMMON_NG_MENU_KEY -> onOpenCommonNg?.invoke()
                    "ng_image_phash" -> managedNgKind = ClassicNgKind.CATALOG_IMAGE_PHASH
                    "extract" -> managedNgKind = ClassicNgKind.CATALOG_EXTRACT
                    "ng_toggle" -> launchCatalogStoreSafely("catalog NG preference persistence") {
                        store.savePreference("compat.catalog.NG機能", if (catalogNgEnabled) "OFF" else "ON")
                    }
                    "reply_priority_toggle" -> persistPreference(
                        preference.copy(replyPriorityEnabled = !preference.replyPriorityEnabled)
                    )
                    "non_priority_toggle" -> persistPreference(
                        preference.copy(showNonPriority = !preference.showNonPriority)
                    )
                }
            }
        )
    }
}

@Composable
internal fun ToshiakiCatalogNgManagerHost(
    board: ClassicBoard,
    catalogImageNgPhashThreshold: Int,
    catalogRules: List<ClassicNgRule>,
    launchCatalogStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    managedNgKindRef: StateRef<ClassicNgKind?>,
    ngRules: List<ClassicNgRule>,
    store: ClassicStore,
    transientMessageRef: StateRef<String?>,
) {
    var managedNgKind by managedNgKindRef
    var transientMessage by transientMessageRef
    fun launchCatalogStoreSafely(operation: String, userMessage: String = " ", block: suspend () -> Unit): Unit = launchCatalogStoreSafelyFn(operation, userMessage, block)
    managedNgKind?.let { kind ->
        val referenceKind = kind.takeIf {
            it == ClassicNgKind.CATALOG_EXTRACT ||
                it == ClassicNgKind.CATALOG_IGNORE ||
                it == ClassicNgKind.CATALOG_REFUSE
        }
        val imageReferenceSource = ClassicImageNgSource.CATALOG.takeIf {
            kind in classicImageNgKinds(ClassicImageNgSource.CATALOG)
        }
        // The word lists are sorted by their normalized text; do that once per rule change, not on
        // every recomposition of the dialog (typing, scrolling) on the main thread.
        val managedRules = remember(ngRules, catalogRules, board.key, kind) {
            when {
                referenceKind != null -> classicCatalogManagementRules(ngRules, board.key, kind)
                imageReferenceSource != null -> classicImageNgManagementRules(
                    ngRules,
                    board.key,
                    imageReferenceSource
                )
                else -> catalogRules.filter { it.kind == kind }
            }
        }
        ToshiakiNgRuleManagementDialog(
            title = when (kind) {
                ClassicNgKind.CATALOG_THREAD -> "NGスレッド"
                ClassicNgKind.CATALOG_WORD -> "NGワード"
                ClassicNgKind.CATALOG_EXTRACT -> "監視ワード"
                ClassicNgKind.CATALOG_IGNORE -> "ＮＧワード"
                ClassicNgKind.CATALOG_REFUSE -> "ＮＧスレッド"
                ClassicNgKind.CATALOG_IMAGE -> "NG画像"
                ClassicNgKind.CATALOG_IMAGE_PHASH -> "NG画像(pHash)"
                else -> "NG管理"
            },
            rules = managedRules,
            imageReferenceBoardName = board.name.takeIf { imageReferenceSource != null },
            phashThreshold = catalogImageNgPhashThreshold.takeIf {
                kind == ClassicNgKind.CATALOG_IMAGE || kind == ClassicNgKind.CATALOG_IMAGE_PHASH
            },
            onPhashThresholdChange = { value ->
                launchCatalogStoreSafely("catalog image threshold persistence") {
                    store.savePreference(
                        classicPreferenceStorageKey("thread", "threadImageNgPhashThreshold"),
                        value.toString()
                    )
                }
            },
            onDelete = { rule ->
                launchCatalogStoreSafely("catalog NG deletion") { store.deleteNgRule(rule.id) }
            },
            onDeleteAll = { rulesToDelete ->
                launchCatalogStoreSafely("catalog NG bulk deletion") {
                    // Only what the dialog listed: selecting every rule of the kind also removed other
                    // boards' rules that were never shown (audit2 S17B-01).
                    val deleteIds = if (referenceKind != null) {
                        classicCatalogBulkDeleteIds(rulesToDelete, board.key, kind)
                    } else {
                        rulesToDelete.map(ClassicNgRule::id)
                    }
                    store.deleteNgRules(deleteIds)
                }
            },
            onEdit = { rule, value, allBoards, memo, isRegex ->
                val normalized = when {
                    imageReferenceSource != null -> rule.normalizedValue
                    // A regular expression is kept as written (18-20 tells case and width apart).
                    isRegex -> value.trim()
                    else -> value.normalizeCompatNgValue()
                }
                if (normalized.isBlank()) {
                    transientMessage = "NGに登録する値を入力してください"
                } else {
                    launchCatalogStoreSafely("catalog NG edit", "NGの更新に失敗しました") {
                        val scopeKey = if (allBoards) "*" else board.key
                        // One replacement: a failed write (or the board gone meanwhile) keeps the old rule (L139: it was
                        // deleted first, and the threads it hid came back).
                        val replacement =
                            rule.copy(
                                id = classicNgRuleId(rule.kind, scopeKey, normalized, isRegex),
                                scopeKey = scopeKey,
                                normalizedValue = normalized,
                                isRegex = isRegex,
                                memo = when {
                                    isRegex -> ""
                                    kind == ClassicNgKind.CATALOG_EXTRACT ||
                                        kind == ClassicNgKind.CATALOG_IGNORE -> value.trim().cutText(MAX_COMPAT_NG_MEMO_CHARS)
                                    else -> memo
                                },
                                createdAtEpochMillis = if (imageReferenceSource != null) {
                                    rule.createdAtEpochMillis
                                } else {
                                    Clock.System.now().toEpochMilliseconds()
                                }
                            )
                        val updated = store.replaceNgRuleMerging(rule.id, replacement)
                        transientMessage = if (updated) "NGを更新しました" else "NGを更新できませんでした"
                    }
                }
            },
            addScopeLabel = "全板に適用",
            referenceKind = referenceKind,
            offerRegex = referenceKind == ClassicNgKind.CATALOG_EXTRACT || referenceKind == ClassicNgKind.CATALOG_IGNORE,
            onAdd = if (
                kind == ClassicNgKind.CATALOG_REFUSE ||
                kind == ClassicNgKind.CATALOG_IMAGE ||
                kind == ClassicNgKind.CATALOG_IMAGE_PHASH
            ) null else { value, allBoards, isRegex ->
                val normalized = if (isRegex) value.trim() else value.normalizeCompatNgValue()
                if (normalized.isBlank()) {
                    transientMessage = "NGに登録する値を入力してください"
                } else {
                    launchCatalogStoreSafely("catalog NG add", "NGの登録に失敗しました") {
                        val scopeKey = if (allBoards) "*" else board.key
                        val added = store.upsertNgRule(
                            ClassicNgRule(
                                id = classicNgRuleId(kind, scopeKey, normalized, isRegex),
                                kind = kind,
                                scopeKey = scopeKey,
                                normalizedValue = normalized,
                                isRegex = isRegex,
                                memo = if (
                                    !isRegex && (kind == ClassicNgKind.CATALOG_EXTRACT ||
                                        kind == ClassicNgKind.CATALOG_IGNORE)
                                ) value.trim().cutText(MAX_COMPAT_NG_MEMO_CHARS) else "",
                                createdAtEpochMillis = Clock.System.now().toEpochMilliseconds()
                            )
                        )
                        transientMessage = if (added) {
                            "NGに登録しました"
                        } else if (referenceKind != null) {
                            "これ以上登録できません！"
                        } else {
                            "NGを登録できませんでした"
                        }
                    }
                }
            },
            onDismiss = { managedNgKind = null }
        )
    }
}

@Composable
internal fun ToshiakiCatalogArchiveSearchHost(
    archiveBaseUrl: String?,
    archiveSearchHistory: List<String>,
    archiveSearchNoticeHidden: Boolean,
    catalogDialogs: ToshiakiCatalogDialogState,
    board: ClassicBoard,
    httpClient: FutachaHttp?,
    launchCatalogStoreSafelyFn: (String, String, suspend () -> Unit) -> Unit,
    localHistory: List<ClassicHistoryEntry>,
    onOpenThread: (CatalogItem) -> Unit,
    store: ClassicStore,
    transientMessageRef: StateRef<String?>,
) {
    var archiveSearchOpen by catalogDialogs.archiveSearchOpenState
    var transientMessage by transientMessageRef
    fun launchCatalogStoreSafely(operation: String, userMessage: String = " ", block: suspend () -> Unit): Unit = launchCatalogStoreSafelyFn(operation, userMessage, block)
    if (archiveSearchOpen) {
        ToshiakiArchiveSearchDialog(
            httpClient = httpClient,
            archiveScope = com.valoser.futacha.shared.network.extractPastSearchScope(board.originalUrl),
            archiveBaseUrl = archiveBaseUrl,
            localHistory = localHistory,
            initialSearchHistory = archiveSearchHistory,
            noticeHidden = archiveSearchNoticeHidden,
            onSearchHistoryChanged = { values ->
                launchCatalogStoreSafely("archive search history persistence") {
                    store.savePreference(
                        TOSHIAKI_ARCHIVE_SEARCH_HISTORY_KEY,
                        serializeCompatArchiveSearchHistory(values)
                    )
                }
            },
            onNoticeHidden = {
                launchCatalogStoreSafely("archive search notice persistence") {
                    store.savePreference(TOSHIAKI_ARCHIVE_SEARCH_NOTICE_HIDDEN_KEY, "ON")
                }
            },
            onDismiss = { archiveSearchOpen = false },
            onSelected = { item ->
                archiveSearchOpen = false
                val sourceUrl = buildCompatArchiveSourceThreadUrl(item)
                if (sourceUrl == null) {
                    transientMessage = "検索結果URLを解釈できませんでした"
                } else {
                    onOpenThread(
                        CatalogItem(
                            id = item.threadId,
                            threadUrl = sourceUrl,
                            title = item.title,
                            thumbnailUrl = item.thumbUrl,
                            fullImageUrl = item.thumbUrl,
                            replyCount = item.replyCount
                        )
                    )
                }
            }
        )
    }
}
