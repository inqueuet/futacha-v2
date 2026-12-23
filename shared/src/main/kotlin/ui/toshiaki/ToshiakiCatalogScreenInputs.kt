package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.Immutable
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.repo.BoardRepository

// Phase 14 stage 5 (7-2 A): ToshiakiCatalogScreen's 44 arguments in three holders: what it shows, what it calls back,
// and the parts it borrows. Data classes, so the screen is skipped when every value is equal; the defaults are the
// ones the arguments had.

/** What the catalog screen shows. */
@Immutable
internal data class ToshiakiCatalogScreenData(
    val board: ClassicBoard,
    val boards: List<ClassicBoard>,
    val isDrawerOpen: Boolean = false,
    val platformAiCommand: FutachaAiCommand? = null,
    val toolbarRefreshToken: Long = 0L,
    val initialToolbarItems: List<ClassicToolbarItem>? = null,
    val preferences: Map<String, String>,
    val ngRules: List<ClassicNgRule>,
    /** The common NG lists as filter-only rules (empty unless applied); never listed or counted. */
    val commonNgRules: List<ClassicNgRule> = emptyList(),
    /** Offers "そ順" / "監視" after the six orders (see ToshiakiCatalogExtraMode.kt); off leaves the dialog as it is. */
    val catalogExtraModesEnabled: Boolean = false,
    val tabs: List<ClassicTab>,
    val activeTabKey: String?,
    val archiveBaseUrl: String?,
    val archiveSearchHistory: List<String>,
    val archiveSearchNoticeHidden: Boolean,
    val localHistory: List<ClassicHistoryEntry>,
    val freshSnapshotRevision: Long?,
    val selectorOpen: Boolean,
    val canUndoClose: Boolean,
    /** Counts the threads created on this board (L37). */
    val createdThreadToken: Long = 0L,
    val explicitCatalogOpen: Boolean = false,
)

/** What the catalog screen calls back. */
@Immutable
internal data class ToshiakiCatalogScreenActions(
    val onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    /** Opens the common NG lists; null (no shared store) leaves the NG menu as it is. */
    val onOpenCommonNg: (() -> Unit)? = null,
    val onFreshSnapshotCommitted: (String, Long) -> Unit,
    val onToggleSelector: () -> Unit,
    val onBack: () -> Unit,
    val onBoardSelected: (ClassicBoard) -> Unit,
    val onOpenDrawer: () -> Unit,
    val onCloseDrawer: () -> Unit,
    val onOpenWatcher: () -> Unit,
    val onCheckUpdates: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenDisplayOptions: () -> Unit,
    val onOpenHelp: () -> Unit,
    val onToolbarEdit: () -> Unit,
    val onOpenBuild: () -> Unit,
    val onOpenThread: (CatalogItem) -> Unit,
    /** `onAdded` runs once the tab is stored, and only then (a failure is told by the app). */
    val onAddTab: (item: CatalogItem, onAdded: () -> Unit) -> Unit,
    val onSelectTab: (ClassicTab) -> Unit,
    val onCloseTab: (ClassicTab) -> Unit,
    val onUndoClose: () -> Unit,
)

/** The parts the catalog screen borrows. */
@Immutable
internal data class ToshiakiCatalogScreenParts(
    val store: ClassicStore,
    val repository: BoardRepository?,
    val httpClient: FutachaHttp?,
)
