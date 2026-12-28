package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.Immutable
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CoroutineScope

// Phase 14 stage 5 (7-2 A): ToshiakiThreadScreen's 56 arguments in three holders: what it shows, what it calls back,
// and the parts it borrows. Data classes, so the screen is skipped when every value is equal; the defaults are the
// ones the arguments had.

/** What the thread screen shows. */
@Immutable
internal data class ToshiakiThreadScreenData(
    val tab: ClassicTab,
    val tabProtected: Boolean,
    val tabs: List<ClassicTab>,
    val isDrawerOpen: Boolean = false,
    val toolbarRefreshToken: Long = 0L,
    val initialToolbarItems: List<ClassicToolbarItem>? = null,
    val threadRefreshToken: Long = 0L,
    /** Shown again after one of this thread's own child screens closed: "スレッドを開いた時に更新" does not apply. */
    val reloadOnOpenSuppressed: Boolean = false,
    val openingVisit: com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit,
    val archiveBaseUrl: String?,
    val archiveSearchHistory: List<String>,
    val archiveSearchNoticeHidden: Boolean,
    val localHistory: List<ClassicHistoryEntry>,
    val preferences: Map<String, String>,
    val ngRules: List<ClassicNgRule>,
    /** The common NG lists as filter-only rules (empty unless applied); never listed or counted. */
    val commonNgRules: List<ClassicNgRule> = emptyList(),
    val selectorOpen: Boolean,
    val selectorPresentation: SelectorPresentation,
    val platformAiCommand: FutachaAiCommand? = null,
    val scrollToBottomRequest: Long?,
    val canUndoClose: Boolean,
)

/** What the thread screen calls back. */
@Immutable
internal data class ToshiakiThreadScreenActions(
    val onDrawerGestureAvailabilityChanged: (Boolean) -> Unit,
    val postRefreshRequested: () -> Boolean = { false },
    val onPostRefreshed: () -> Unit = {},
    val onSaveNotice: (String) -> Unit,
    /** Opens the common NG lists; null (no shared store) leaves the NG menu as it is. */
    val onOpenCommonNg: (() -> Unit)? = null,
    val onPlatformAiCommandConsumed: (FutachaAiCommand) -> Unit = {},
    val onToggleSelector: () -> Unit,
    val onSelectTab: (ClassicTab) -> Unit,
    val onPersistScrollAnchor: (String, ScrollAnchor) -> Unit,
    val onScrollAnchorObserved: (String, ScrollAnchor) -> Unit,
    val onCloseTab: (ClassicTab) -> Unit,
    val onOpenDrawer: () -> Unit,
    val onCloseDrawer: () -> Unit,
    val onCheckUpdates: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenDisplayOptions: () -> Unit,
    val onOpenHelp: () -> Unit,
    val onToolbarEdit: () -> Unit,
    val onOpenPost: () -> Unit,
    val onOpenPostWithText: (String, com.valoser.futacha.shared.classic.ClassicOpeningTextPlacement) -> Unit,
    val onQuickReply: (String) -> Unit,
    val onOpenGallery: () -> Unit,
    val onOpenViewer: (Int, String?) -> Unit,
    val onOpenSingleViewer: (String, String, Int) -> Unit,
    val onOpenInlineUrl: (String) -> Boolean,
    val onUndoClose: () -> Unit,
    val onArchiveReportEnqueued: (Int) -> Unit,
    val onOpenArchiveItem: (ArchiveSearchItem) -> Unit,
    val onBack: () -> Unit,
)

/** The parts the thread screen borrows. */
@Immutable
internal data class ToshiakiThreadScreenParts(
    val stateStore: AppStateStore?,
    val repository: BoardRepository?,
    val httpClient: FutachaHttp?,
    val cookieRepository: CookieRepository?,
    val fileSystem: FileSystem?,
    val longRunningScope: com.valoser.futacha.shared.ui.LastingWork,
    /** The thread save running in the workspace, shown again when its thread comes back (L48). */
    val pageSaves: ToshiakiPageSaves,
    val store: ClassicStore,
)
