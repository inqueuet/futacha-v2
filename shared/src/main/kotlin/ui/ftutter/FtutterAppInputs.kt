package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.futaber.FutaberAiInbox
import com.valoser.futacha.shared.ui.futaber.FutaberMediaServices

// Phase 14 stage 5 (7-2 A): FtutterApp's 24 arguments in three holders: what it shows, what it calls back, and the
// parts it borrows. Data classes, so the screen is skipped exactly when every value is equal, as it was with the
// separate arguments; @Immutable, because the screen only reads them (a new value comes as a new holder).

/** What the screen shows: the stored lists and settings, the version, and the requests it is opened with. */
@Immutable
internal data class FtutterAppData(
    val boards: List<BoardSummary>,
    val history: List<ThreadHistoryEntry>,
    val preferences: Map<String, String>,
    val ngRules: List<ClassicNgRule>,
    val appVersion: String,
    val initialThreadDeepLink: String?,
    val initialBoardDeepLink: String?,
    val externalNotice: String?,
)

/** What the screen calls back. */
@Immutable
internal data class FtutterAppActions(
    val onThreadDeepLinkConsumed: (String) -> Unit,
    val onBoardDeepLinkConsumed: (String) -> Unit,
    val onWatchAlertSettingChangeRequested: ((Boolean) -> Unit)?,
    val onExternalNoticeShown: () -> Unit,
    val onArchiveReportEnqueued: ((Int) -> Unit)?,
    val onArchiveReportEnabledChanged: (Boolean) -> Unit,
    val onRefreshHistory: suspend () -> Unit,
    /** Writes a setting and answers whether it was written ([FtutterPreferenceWriter.save]). */
    val savePreference: (String, String, (FtutterStoredWrite) -> Unit) -> Unit,
    /** 保存されている値に変更を当てる（監査M2）。変換が null なら書かない。書けたかどうかを答える。 */
    val editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit, (FtutterStoredWrite) -> Unit) -> Unit,
    /** As [editPreference], answering once written or not (the post sheet's draft: it closes only once kept). */
    val editPreferenceNow: suspend (String, com.valoser.futacha.shared.classic.StoredEdit) -> FtutterStoredWrite,
    /** Writes an import's settings in turn with the other writes (re-audit L28); null writes them directly as before. */
    val importPreferences: (suspend (Map<String, com.valoser.futacha.shared.classic.StoredEdit>) -> Unit)? = null,
)

/** The parts the screen borrows from the runtime. */
@Immutable
internal data class FtutterAppParts(
    val repository: BoardRepository,
    val stateStore: AppStateStore,
    val mediaServices: FutaberMediaServices?,
    val autoSavedThreadRepository: SavedThreadRepository?,
    val aiInbox: FutaberAiInbox?,
    val mediaHost: @Composable (@Composable () -> Unit) -> Unit,
)
