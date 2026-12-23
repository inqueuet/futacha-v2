package com.valoser.futacha.shared.ui.futaber

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.util.StateRef
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.isMockBoard
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.debounce

// Inline: it runs in the caller's group, as the code it was split from did (RecompositionCountTest counts a function of its own).
@Suppress("NOTHING_TO_INLINE")
@Composable
internal inline fun FutaberPostDraftEffects(
    appPosting: FutaberAppPostState,
    boards: List<BoardSummary>,
    displaySettings: FutaberDisplaySettings,
    noinline editDrafts: ((List<FutaberDraft>) -> List<FutaberDraft>) -> Unit,
    noinline editDraftsOrElse: ((List<FutaberDraft>) -> List<FutaberDraft>, () -> Unit) -> Unit,
    mediaServices: FutaberMediaServices?,
    noinline notify: (String) -> Unit,
    postAttachment: FutaberAttachment,
    postCommentRef: StateRef<String>,
    postSubjectRef: StateRef<String>,
    postTargetRef: StateRef<FutaberPostTarget?>,
    preferences: Map<String, String>,
    repository: BoardRepository,
    noinline saveDraftNow: (FutaberPostTarget, String, String) -> Unit,
    scope: CoroutineScope,
) {
    var attachmentOwnerKey by appPosting.attachmentOwnerKeyState
    var postCapabilities by appPosting.postCapabilitiesState
    var postComment by postCommentRef
    var postSubject by postSubjectRef
    var postTarget by postTargetRef
    val latestSaveDraftNow by rememberUpdatedState(saveDraftNow)
    LaunchedEffect(postTarget?.draftKey) {
        val target = postTarget ?: return@LaunchedEffect
        snapshotFlow { postSubject to postComment }.debounce(400).collect { (subject, comment) ->
            latestSaveDraftNow(target, subject, comment)
        }
    }
    // The board's own limits (size, formats, whether replies may carry a file), refreshed when writing starts.
    LaunchedEffect(postTarget?.draftKey) {
        val target = postTarget ?: return@LaunchedEffect
        val targetBoard = boards.firstOrNull { it.id == target.boardId } ?: return@LaunchedEffect
        val fallback = com.valoser.futacha.shared.network.defaultBoardPostingCapabilities(targetBoard.url)
        postCapabilities = fallback
        if (targetBoard.isMockBoard()) return@LaunchedEffect
        try {
            postCapabilities = repository.getPostingCapabilities(targetBoard.url, (target as? FutaberPostTarget.Reply)?.threadId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Logger.e(FUTABER_TAG, "Posting capabilities unavailable; using the board's known limits", error)
        }
    }
    // The extension "下書きに添付も残す": the attachment goes with the draft (FutaberStoredState.kt).
    FutaberDraftAttachmentSync(
        enabled = displaySettings.extDraftAttachment,
        fileSystem = mediaServices?.fileSystem,
        scope = scope,
        target = postTarget,
        attachment = postAttachment,
        boards = boards,
        currentTargetKey = { postTarget?.draftKey },
        capabilitiesFor = { target ->
            postCapabilities ?: boards.firstOrNull { it.id == target.boardId }
                ?.let { com.valoser.futacha.shared.network.defaultBoardPostingCapabilities(it.url) }
        },
        loadDrafts = {
            decodeFutaberDrafts(mediaServices?.store?.loadPreference(FutaberPreferenceKeys.DRAFTS) ?: preferences[FutaberPreferenceKeys.DRAFTS])
        },
        editDrafts = editDrafts,
        editDraftsOrElse = editDraftsOrElse,
        adoptOwner = { attachmentOwnerKey = it },
        notify = notify
    )
}

// Inline: it runs in the caller's group, as the code it was split from did (RecompositionCountTest counts a function of its own).
@Suppress("NOTHING_TO_INLINE")
@Composable
internal inline fun FutaberAimogeCalendarHost(
    noinline addBoardAndOpen: (FutaberBoardAddRequest) -> Unit,
    appPanels: FutaberAppPanelState,
    boards: List<BoardSummary>,
    initialBoardDeepLink: String?,
    initialThreadDeepLink: String?,
    noinline notify: (String) -> Unit,
    noinline onBoardDeepLinkConsumed: (String) -> Unit,
    noinline onThreadDeepLinkConsumed: (String) -> Unit,
    noinline openBoardCatalog: (BoardSummary) -> Unit,
    noinline openRef: (BoardSummary, FutaberThreadRef) -> Unit,
) {
    var aimogeCalendarOpen by appPanels.aimogeCalendarOpenState
    if (aimogeCalendarOpen) {
        com.valoser.futacha.shared.ui.aimoge.AimogeEventCalendarDialog(
            onOpenThread = { row ->
                val threadId = row.threadId
                val owner = com.valoser.futacha.shared.ui.aimoge.aimogeCalendarBoardIn(boards, row)
                val request = if (threadId != null && owner == null) {
                    futaberBoardAddRequest(row.threadUrl.orEmpty(), threadId = threadId, title = row.title)
                } else null
                when {
                    threadId == null -> Unit
                    owner != null -> {
                        aimogeCalendarOpen = false
                        openRef(owner, FutaberThreadRef(owner.id, threadId, row.title, row.thumbnailUrl.orEmpty(), 0))
                    }
                    request != null -> {
                        aimogeCalendarOpen = false
                        addBoardAndOpen(request)
                    }
                    // Kept open, as in the other modes: the reason is shown and another event can be picked.
                    else -> notify("この板（/${row.slug}/）を開けません")
                }
            },
            onDismiss = { aimogeCalendarOpen = false }
        )
    }
    // Links from other apps. The board must be registered here; a link to one that is not says so instead of doing nothing.
    LaunchedEffect(initialThreadDeepLink, boards) {
        val raw = initialThreadDeepLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (boards.isEmpty()) return@LaunchedEffect
        val parsed = com.valoser.futacha.shared.site.canonicalizeThreadUrl(raw)
        val target = parsed?.let { link ->
            boards.firstOrNull { com.valoser.futacha.shared.site.canonicalizeBoardUrl(it.url) == link.canonicalBoardUrl }
        }
        if (parsed != null && target != null) {
            openRef(target, FutaberThreadRef(target.id, parsed.threadNo, "", "", 0))
        } else {
            futaberBoardAddRequest(raw)?.let(addBoardAndOpen)
                ?: notify("このリンクの板が登録されていません。板一覧から追加してください")
        }
        onThreadDeepLinkConsumed(raw)
    }
    LaunchedEffect(initialBoardDeepLink, boards) {
        val raw = initialBoardDeepLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (boards.isEmpty()) return@LaunchedEffect
        val canonical = com.valoser.futacha.shared.site.canonicalizeBoardUrl(raw)
        val target = canonical?.let { link -> boards.firstOrNull { com.valoser.futacha.shared.site.canonicalizeBoardUrl(it.url) == link } }
        if (target != null) {
            openBoardCatalog(target)
        } else {
            futaberBoardAddRequest(raw)?.let(addBoardAndOpen)
                ?: notify("このリンクの板が登録されていません。板一覧から追加してください")
        }
        onBoardDeepLinkConsumed(raw)
    }
}

// Inline: it runs in the caller's group, as the code it was split from did (RecompositionCountTest counts a function of its own).
@Suppress("NOTHING_TO_INLINE")
@Composable
internal inline fun FutaberSettingsHost(
    appVersion: String,
    boards: List<BoardSummary>,
    catalogImageRules: List<ClassicNgRule>,
    catalogNgWordsRef: StateRef<List<String>>,
    catalogThreadRules: List<ClassicNgRule>,
    catalogWordRules: List<ClassicNgRule>,
    deleteKeyRef: StateRef<String>,
    noinline deleteNgRule: (String) -> Unit,
    noinline deleteNgRules: (Collection<String>) -> Unit,
    displaySettings: FutaberDisplaySettings,
    history: List<ThreadHistoryEntry>,
    imageNgRules: List<ClassicNgRule>,
    noinline launchStore: (String, suspend () -> Unit) -> Unit,
    noinline changeDeleteKey: (String) -> Unit,
    mediaServices: FutaberMediaServices?,
    ngHeadersRef: StateRef<List<String>>,
    ngWordsRef: StateRef<List<String>>,
    noinline notify: (String) -> Unit,
    noinline onArchiveReportEnabledChanged: (Boolean) -> Unit,
    noinline onWatchAlertSettingChangeRequested: ((Boolean) -> Unit)?,
    parityB7b: FutaberNgDetailState,
    postSettings: FutaberPostSettings,
    preferences: Map<String, String>,
    noinline registerNgThreadTarget: (FutaberNgThreadTarget) -> Unit,
    settingsOpenRef: StateRef<Boolean>,
    stateStore: AppStateStore,
    themeMode: FutaberThemeMode,
    threadDetailRules: List<ClassicNgRule>,
    watcherOpenRef: StateRef<Boolean>,
    noinline writePreference: (String, String) -> Unit,
) {
    val catalogNgWords by catalogNgWordsRef
    val deleteKey by deleteKeyRef
    val ngHeaders by ngHeadersRef
    val ngWords by ngWordsRef
    var settingsOpen by settingsOpenRef
    var watcherOpen by watcherOpenRef
    if (settingsOpen) {
        com.valoser.futacha.shared.ui.board.settings.SettingsFontScale(preferences) {
            FutaberSettingsScreen(
                themeMode = themeMode,
                onThemeModeChange = { writePreference(FutaberPreferenceKeys.THEME, it.persistedValue) },
                settings = displaySettings,
                onSettingChange = writePreference,
                postSettings = postSettings,
                deleteKey = deleteKey,
                onPostSettingsChange = { name, email, confirm ->
                    writePreference(FutaberPreferenceKeys.POST_NAME, name)
                    writePreference(FutaberPreferenceKeys.POST_EMAIL, email)
                    writePreference(FutaberPreferenceKeys.POST_CONFIRM, if (confirm) "ON" else "OFF")
                },
                onDeleteKeyChange = changeDeleteKey,
                ngWords = ngWords,
                ngHeaders = ngHeaders,
                catalogNgWords = catalogNgWords,
                catalogThreadRules = catalogThreadRules,
                catalogWordRules = catalogWordRules,
                catalogImageRules = catalogImageRules,
                imageNgRules = imageNgRules,
                threadDetailRules = threadDetailRules,
                // Worked out only when the list is opened (it keys every history row).
                threadNgScopeTitles = { wanted -> futaberThreadNgScopeTitles(history, boards, wanted) },
                onDeleteNgRule = deleteNgRule,
                onDeleteNgRules = deleteNgRules,
                // Each edit is applied to the list stored at that moment, so two quick "×" both count.
                onEditCatalogNgWords = { edit -> launchStore("save catalog NG words") { stateStore.updateCatalogNgWords(edit).orThrow() } },
                onEditNgWords = { edit -> launchStore("save NG words") { stateStore.updateNgWords(edit).orThrow() } },
                onEditNgHeaders = { edit -> launchStore("save NG headers") { stateStore.updateNgHeaders(edit).orThrow() } },
                mediaServices = mediaServices,
                appVersion = appVersion,
                stateStore = stateStore,
                onOpenNotifications = { watcherOpen = true },
                onWatchAlertSettingChangeRequested = onWatchAlertSettingChangeRequested,
                onNotice = notify,
                onArchiveReportEnabledChanged = onArchiveReportEnabledChanged,
                onClose = { settingsOpen = false; parityB7b.settingsAtNg = false },
                startAtNg = parityB7b.settingsAtNg,
                watchWords = stateStore.observedWatchWords.collectAsStateWithLifecycle(emptyList<String>()).value,
                boardWatchWordCount = stateStore.observedBoardWatchWords.collectAsStateWithLifecycle(emptyMap<String, List<String>>()).value.size,
                onEditWatchWords = { edit -> launchStore("save watch words") { stateStore.updateWatchWords(edit).orThrow() } },
                // C33: an NG thread typed by its address, kept as the catalog's long press keeps it.
                ngThreadTarget = { input -> futaberNgThreadTarget(input, boards) },
                onAddNgThread = { target -> registerNgThreadTarget(target) },
                onShareBoardsWithPatrol = {
                    mediaServices?.store?.let { shared -> launchStore("share the boards with the patrol") { shared.importModernBoards(boards) } }
                }
            )
        }
    }
}
