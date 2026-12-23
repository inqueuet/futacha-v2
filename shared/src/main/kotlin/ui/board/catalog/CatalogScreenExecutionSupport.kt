package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.ui.board.whileSendingThrowing
import kotlinx.coroutines.job
import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.network.ArchiveSearchScope
import com.valoser.futacha.shared.network.buildDirectArchiveSearchItems
import com.valoser.futacha.shared.network.ArchiveSources
import com.valoser.futacha.shared.network.searchPastThreads
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlin.coroutines.coroutineContext
import com.valoser.futacha.shared.ui.board.thread.CATALOG_CREATE_THREAD_SENDING_MESSAGE
import com.valoser.futacha.shared.ui.board.buildPastThreadSearchErrorMessage
import com.valoser.futacha.shared.ui.board.httpClient
import com.valoser.futacha.shared.ui.board.normalizePastThreadSearchQuery
import com.valoser.futacha.shared.ui.board.onHistoryRefresh
import com.valoser.futacha.shared.ui.board.stateStore
import com.valoser.futacha.shared.ui.board.CreateThreadDraft
import com.valoser.futacha.shared.ui.board.AtomicStringListPersister

internal typealias CatalogPartialUpdate = suspend (CatalogPageContent) -> Unit

internal typealias CatalogLoadItems = suspend (
    BoardSummary,
    CatalogMode,
    CatalogPartialUpdate
) -> CatalogPageContent

internal fun buildCatalogHistoryRefreshSuccessMessage(): String = "履歴を更新しました"

internal fun buildCatalogHistoryRefreshBusyMessage(): String = "履歴更新はすでに実行中です"

internal fun buildCatalogHistoryRefreshFailureMessage(error: Throwable): String {
    return com.valoser.futacha.shared.ui.historyRefreshFailureMessage(error)
}

internal fun buildCatalogRefreshSuccessMessage(): String = "カタログを更新しました"

internal fun buildCatalogPastThreadSearchFailureMessage(error: Throwable): String {
    return if (error is kotlinx.coroutines.TimeoutCancellationException) {
        "検索がタイムアウトしました"
    } else {
        buildPastThreadSearchErrorMessage(error)
    }
}

internal fun buildCatalogPastThreadSearchInterruptedMessage(): String = "検索を中断しました"

internal fun buildCatalogPastThreadSearchClientUnavailableMessage(): String {
    return "ネットワーククライアントが利用できません"
}

internal data class CatalogPersistenceBindings(
    val persistCatalogNgWords: (List<String>) -> Unit,
    val persistGlobalWatchWords: (List<String>) -> Unit,
    val persistBoardWatchWords: (List<String>) -> Unit,
    /** Tells how it went after the write; tells nothing where there is no store. */
    val clearBoardWatchWordsOverride: (told: (com.valoser.futacha.shared.state.WordListEdit) -> Unit) -> Unit
)

internal fun buildCatalogPersistenceBindings(
    coroutineScope: CoroutineScope,
    stateStore: AppStateStore?,
    currentBoardSettingKeys: () -> com.valoser.futacha.shared.state.BoardSettingKeys? = { null },
    onFallbackCatalogNgWordsChanged: (List<String>) -> Unit,
    onFallbackWatchWordsChanged: (List<String>) -> Unit
): CatalogPersistenceBindings {
    return CatalogPersistenceBindings(
        persistCatalogNgWords = AtomicStringListPersister(
            // With a store every edit is re-applied to the latest list (atomicEdit); a whole list is written only
            // where there is no store.
            replace = { updated -> if (stateStore == null) onFallbackCatalogNgWordsChanged(updated) },
            atomicEdit = stateStore?.let { store ->
                { edit, told -> coroutineScope.launch { told(store.updateCatalogNgWords(edit)) } }
            }
        ),
        persistGlobalWatchWords = AtomicStringListPersister(
            // With a store every edit is re-applied to the latest list (atomicEdit); a whole list is written only
            // where there is no store.
            replace = { updated -> if (stateStore == null) onFallbackWatchWordsChanged(updated) },
            atomicEdit = stateStore?.let { store ->
                { edit, told -> coroutineScope.launch { told(store.updateWatchWords(edit)) } }
            }
        ),
        persistBoardWatchWords = AtomicStringListPersister(
            // With a store every edit is re-applied to the latest list (atomicEdit); a whole list is written only
            // where there is no store.
            replace = { updated -> if (stateStore == null) onFallbackWatchWordsChanged(updated) },
            atomicEdit = stateStore?.let { store ->
                { edit, told ->
                    coroutineScope.launch {
                        val boardKeys = currentBoardSettingKeys()
                        told(if (boardKeys != null) store.updateBoardWatchWords(boardKeys, edit) else store.updateWatchWords(edit))
                    }
                }
            }
        ),
        clearBoardWatchWordsOverride = { told ->
            if (stateStore != null) {
                coroutineScope.launch {
                    currentBoardSettingKeys()?.let { boardKeys -> told(stateStore.clearBoardWatchWordsOverride(boardKeys)) }
                }
            }
        }
    )
}

/**
 * Rethrows [error] when it is a real cancellation. A [TimeoutCancellationException] raised by the
 * load's own withTimeout is not one: it must be handled as a failure so the UI never stays Loading.
 */
private suspend fun rethrowUnlessCatalogLoadTimeout(error: Exception) {
    if (error is TimeoutCancellationException) {
        // The enclosing job itself may have been cancelled at the same time.
        currentCoroutineContext().ensureActive()
    } else if (error is CancellationException) {
        throw error
    }
}

private fun buildCatalogLoadFailureMessage(error: Throwable): String =
    if (error is TimeoutCancellationException) "タイムアウト: サーバーが応答しません"
    else buildCatalogLoadErrorMessage(error)

internal data class CatalogExecutionBindings(
    val handleHistoryRefresh: () -> Unit,
    val performRefresh: () -> Unit,
    val runPastThreadSearch: (String, ArchiveSearchScope?) -> Boolean
)

internal data class CatalogInitialLoadBindings(
    val loadInitialCatalog: () -> Unit
)

internal data class CatalogCreateThreadBindings(
    val resetCreateThreadDraft: () -> Unit,
    val submitCreateThread: () -> Unit
)

internal fun buildCatalogInitialLoadBindings(
    coroutineScope: CoroutineScope,
    currentBoard: () -> BoardSummary?,
    currentCatalogMode: () -> CatalogMode,
    currentCatalogLoadGeneration: () -> Long,
    setCatalogLoadGeneration: (Long) -> Unit,
    currentCatalogLoadJob: () -> Job?,
    setCatalogLoadJob: (Job?) -> Unit,
    setIsRefreshing: (Boolean) -> Unit,
    setCatalogUiState: (CatalogUiState) -> Unit,
    setLastCatalogItems: (List<CatalogItem>) -> Unit,
    loadCatalogItems: CatalogLoadItems,
    showSnackbar: suspend (String) -> Unit
): CatalogInitialLoadBindings {
    return CatalogInitialLoadBindings(
        loadInitialCatalog = load@{
            val board = currentBoard()
            if (board == null) {
                setCatalogLoadGeneration(nextCatalogRequestGeneration(currentCatalogLoadGeneration()))
                currentCatalogLoadJob()?.cancel()
                setCatalogLoadJob(null)
                setIsRefreshing(false)
                setCatalogUiState(CatalogUiState.Error("板が選択されていません"))
                return@load
            }
            val requestGeneration = nextCatalogRequestGeneration(currentCatalogLoadGeneration())
            setCatalogLoadGeneration(requestGeneration)
            currentCatalogLoadJob()?.cancel()
            setIsRefreshing(false)
            setCatalogUiState(CatalogUiState.Loading)
            setCatalogLoadJob(
                coroutineScope.launch {
                    val runningJob = coroutineContext[Job]
                    var hasAppliedCatalog = false
                    // Shown after the refreshing state is cleared: showSnackbar
                    // suspends until the snackbar is dismissed.
                    var resultMessage: String? = null
                    // The order this load is made for, carried by the list it shows.
                    val loadedMode = currentCatalogMode()
                    suspend fun applyCatalog(catalog: CatalogPageContent, partial: Boolean = false) {
                        if (!shouldApplyCatalogRequestResult(isActive, currentCatalogLoadGeneration(), requestGeneration)) {
                            return
                        }
                        hasAppliedCatalog = true
                        setCatalogUiState(CatalogUiState.Success(catalog, loadedFor = loadedMode, partial = partial))
                        setLastCatalogItems(catalog.items)
                    }
                    try {
                        val catalog = withTimeout(CATALOG_LOAD_TIMEOUT_MS) {
                            run {
                                loadCatalogItems(board, loadedMode) { applyCatalog(it, partial = true) }
                            }
                        }
                        applyCatalog(catalog)
                    } catch (e: Exception) {
                        // withTimeout reports its own expiry as a CancellationException. Only a real
                        // cancellation of this load may be rethrown; the timeout must end in Error.
                        rethrowUnlessCatalogLoadTimeout(e)
                        if (
                            !hasAppliedCatalog &&
                            shouldApplyCatalogRequestResult(isActive, currentCatalogLoadGeneration(), requestGeneration)
                        ) {
                            setCatalogUiState(CatalogUiState.Error(buildCatalogLoadFailureMessage(e)))
                        } else if (shouldApplyCatalogRequestResult(isActive, currentCatalogLoadGeneration(), requestGeneration)) {
                            // A part of the list came: it stays, and that the rest did not is told.
                            resultMessage = buildCatalogRefreshFailureMessage()
                        }
                    } finally {
                        if (runningJob != null && currentCatalogLoadJob() == runningJob) {
                            setCatalogLoadJob(null)
                        }
                    }
                    resultMessage?.let { showSnackbar(it) }
                }
            )
        }
    )
}

internal fun buildCatalogCreateThreadBindings(
    coroutineScope: CoroutineScope,
    /** The send runs here: it goes on to its end when the screen goes. */
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    activeRepository: BoardRepository,
    currentBoard: () -> BoardSummary?,
    stateStore: AppStateStore?,
    currentDraft: () -> CreateThreadDraft,
    currentImage: () -> com.valoser.futacha.shared.util.SanitizedAttachment?,
    currentPendingImage: () -> ImageData? = { null },
    currentIsSubmitting: () -> Boolean,
    setIsSubmitting: (Boolean) -> Unit,
    /** The send in flight (what it took from the form) from just before its request, null once it ended. No default. */
    setSendAttempt: (com.valoser.futacha.shared.ui.board.FutachaSendAttempt?) -> Unit,
    /** Where the send is recorded while it goes (filled by the form's draft persistence). No default. */
    sendRecord: com.valoser.futacha.shared.ui.board.FutachaSendRecord,
    setCreateThreadDraft: (CreateThreadDraft) -> Unit,
    setCreateThreadImage: (com.valoser.futacha.shared.util.SanitizedAttachment?) -> Unit,
    setCreateThreadPendingImage: (ImageData?) -> Unit = {},
    setShowCreateThreadDialog: (Boolean) -> Unit,
    updateLastUsedDeleteKey: (String) -> Unit,
    showSnackbar: suspend (String) -> Unit,
    showCreateThreadFailure: suspend (Throwable) -> Unit = { error ->
        showSnackbar(buildCreateThreadFailureMessage(error))
    },
    performRefresh: () -> Unit
): CatalogCreateThreadBindings {
    val resetDraft: () -> Unit = {
        // Long texts kept apart for the saved state go with them (sent or cleared).
        currentDraft().let { com.valoser.futacha.shared.util.SavedTextFiles.forget(it.name, it.email, it.title, it.comment) }
        setCreateThreadDraft(emptyCreateThreadDraft())
        setCreateThreadImage(null)
        // Design 4-2 (e): the restored picture the form has not taken yet goes too.
        setCreateThreadPendingImage(null)
    }
    return CatalogCreateThreadBindings(
        resetCreateThreadDraft = resetDraft,
        submitCreateThread = submit@{
            if (currentIsSubmitting()) {
                coroutineScope.launch {
                    showSnackbar(CATALOG_CREATE_THREAD_SENDING_MESSAGE)
                }
                return@submit
            }
            val board = currentBoard()
            if (board == null) {
                setShowCreateThreadDialog(false)
                coroutineScope.launch {
                    showSnackbar(buildCreateThreadBoardMissingMessage())
                }
                return@submit
            }
            // Design 4-2: a restored picture the form has not taken yet is not sent (the form takes it while open).
            if (currentPendingImage() != null) return@submit
            val draft = currentDraft()
            val trimmedPassword = normalizeCreateThreadPasswordForSubmit(draft.password)
            if (trimmedPassword.isNotBlank()) {
                updateLastUsedDeleteKey(trimmedPassword)
            }
            val imageData = currentImage()
            val sent = createThreadSentContent(draft, imageData, currentPendingImage())
            // F-1: the あいもげ 2nd and 3rd pictures are taken now, while the form still shows them; it closes first.
            val aimogeExtras = com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras.captureForPost(board.url, imageData)
            setIsSubmitting(true)
            lastingWork.launchAlwaysCleaning(cleanUp = { setSendAttempt(null); setIsSubmitting(false) }) {
                try {
                    val needsPostingNotice = stateStore?.hasShownPostingNotice?.first() == false
                    if (needsPostingNotice) {
                        // Not stored (logged there): the notice is only shown once more the next time.
                        val _ = stateStore.setHasShownPostingNotice(true)
                    }
                    setShowCreateThreadDialog(false)
                    // What this send takes (fixed at the press); a later edit of the form opened again is a draft of its own.
                    val attempt = com.valoser.futacha.shared.ui.board.FutachaSendAttempt(
                        com.valoser.futacha.shared.ui.board.FutachaDraftFields(
                            draft.name, draft.email, draft.title, draft.comment, imageData?.image,
                        ),
                    )
                    setSendAttempt(attempt)
                    // Recorded before the request goes: a form opened after the app ended says what may have happened to it.
                    val threadId = sendRecord.whileSendingThrowing(attempt) {
                        com.valoser.futacha.shared.repo.aimoge.withAimogeExtras(aimogeExtras) { activeRepository.createThread(
                            board = board.url,
                            name = draft.name,
                            email = draft.email,
                            subject = draft.title,
                            comment = draft.comment,
                            password = trimmedPassword,
                            attachment = imageData,
                            textOnly = imageData == null
                        ) }
                    }
                    // showSnackbar suspends until the snackbar is dismissed;
                    // clear the posted draft and refresh first, otherwise
                    // leaving the screen meanwhile kept the draft (re-post risk).
                    // Only while the form still shows what was sent: the form opened again and written on while sending
                    // keeps what was written (as a reply's does).
                    val shown = currentDraft()
                    val now = createThreadSentContent(shown, currentImage(), currentPendingImage())
                    if (sent.isStillShownBy(now)) {
                        val still = sent.stillSent(now)
                        // A name, a mail or a delete key changed while sending keeps its new value (and its long text
                        // kept apart for the saved state); the rest goes as a reset does.
                        com.valoser.futacha.shared.util.SavedTextFiles.forget(
                            *listOfNotNull(shown.name.takeIf { still.name }, shown.email.takeIf { still.email }, shown.title, shown.comment).toTypedArray()
                        )
                        setCreateThreadDraft(
                            emptyCreateThreadDraft().copy(
                                name = if (still.name) "" else shown.name,
                                email = if (still.email) "" else shown.email,
                                password = if (still.password) "" else shown.password,
                            )
                        )
                        setCreateThreadImage(null)
                        setCreateThreadPendingImage(null)
                    }
                    performRefresh()
                    // On its own work, as the failure below: the form's screen may be gone (it told nobody then).
                    lastingWork.launch { showSnackbar(buildCreateThreadSuccessMessage(threadId)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // On its own work: a notice waits until it goes away, and the send has ended already (the screen said
                    // "sending" and refused Back until then).
                    lastingWork.launch { showCreateThreadFailure(e) }
                }
            }
        }
    )
}

internal fun buildCatalogExecutionBindings(
    coroutineScope: CoroutineScope,
    currentIsHistoryRefreshing: () -> Boolean,
    setIsHistoryRefreshing: (Boolean) -> Unit,
    onHistoryRefresh: suspend () -> Unit,
    showSnackbar: suspend (String) -> Unit,
    currentBoard: () -> BoardSummary?,
    currentCatalogMode: () -> CatalogMode,
    currentIsRefreshing: () -> Boolean,
    currentCatalogLoadGeneration: () -> Long,
    setCatalogLoadGeneration: (Long) -> Unit,
    setIsRefreshing: (Boolean) -> Unit,
    currentCatalogLoadJob: () -> Job?,
    setCatalogLoadJob: (Job?) -> Unit,
    setCatalogUiState: (CatalogUiState) -> Unit,
    setLastCatalogItems: (List<CatalogItem>) -> Unit,
    loadCatalogItems: CatalogLoadItems,
    currentPastSearchRuntimeState: () -> CatalogPastSearchRuntimeState,
    setPastSearchRuntimeState: (CatalogPastSearchRuntimeState) -> Unit,
    httpClient: FutachaHttp?,
    archiveSearchJson: Json,
    /** What the screen shows now; null when the caller does not say (nothing is changed then). */
    currentCatalogUiState: () -> CatalogUiState? = { null }
): CatalogExecutionBindings {
    return CatalogExecutionBindings(
        handleHistoryRefresh = handleHistoryRefresh@{
            if (currentIsHistoryRefreshing()) return@handleHistoryRefresh
            setIsHistoryRefreshing(true)
            // Cleared early below (before the snackbar, which waits until dismissed), and here however the job ends.
            coroutineScope.launchAlwaysCleaning(cleanUp = { setIsHistoryRefreshing(false) }) {
                // showSnackbar suspends until the snackbar is dismissed, so the
                // refreshing state is cleared before it is shown.
                val message = try {
                    run {
                        onHistoryRefresh()
                    }
                    buildCatalogHistoryRefreshSuccessMessage()
                } catch (e: HistoryRefresher.RefreshAlreadyRunningException) {
                    buildCatalogHistoryRefreshBusyMessage()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    buildCatalogHistoryRefreshFailureMessage(e)
                } finally {
                    setIsHistoryRefreshing(false)
                }
                showSnackbar(message)
            }
        },
        performRefresh = refresh@{
            val board = currentBoard() ?: return@refresh
            when (resolveCatalogRefreshAvailability(currentIsRefreshing())) {
                CatalogRefreshAvailability.Busy -> return@refresh
                CatalogRefreshAvailability.Ready -> Unit
            }
            val requestGeneration = nextCatalogRequestGeneration(currentCatalogLoadGeneration())
            setCatalogLoadGeneration(requestGeneration)
            setIsRefreshing(true)
            currentCatalogLoadJob()?.cancel()
            // Finished early below (before the snackbar, which waits until dismissed), and here however the job ends.
            fun finishIfStillThis(job: Job) {
                if (
                    shouldFinalizeCatalogRefresh(
                        isSameRunningJob = currentCatalogLoadJob() == job,
                        currentGeneration = currentCatalogLoadGeneration(),
                        requestGeneration = requestGeneration
                    )
                ) {
                    setIsRefreshing(false)
                    setCatalogLoadJob(null)
                }
            }
            setCatalogLoadJob(
                coroutineScope.launchAlwaysCleaning(cleanUp = ::finishIfStillThis) {
                    val runningJob = coroutineContext.job
                    var hasAppliedCatalog = false
                    // Shown after the refreshing state is cleared: showSnackbar
                    // suspends until the snackbar is dismissed.
                    var resultMessage: String? = null
                    // The order this load is made for, carried by the list it shows.
                    val loadedMode = currentCatalogMode()
                    suspend fun applyCatalog(catalog: CatalogPageContent, partial: Boolean = false) {
                        if (!shouldApplyCatalogRequestResult(isActive, currentCatalogLoadGeneration(), requestGeneration)) {
                            return
                        }
                        hasAppliedCatalog = true
                        setCatalogUiState(CatalogUiState.Success(catalog, loadedFor = loadedMode, partial = partial))
                        setLastCatalogItems(catalog.items)
                    }
                    try {
                        clearCatalogWatchSourceCache(board.url)
                        val catalog = withTimeout(CATALOG_LOAD_TIMEOUT_MS) {
                            run {
                                loadCatalogItems(board, loadedMode) { applyCatalog(it, partial = true) }
                            }
                        }
                        applyCatalog(catalog)
                        resultMessage = buildCatalogRefreshSuccessMessage()
                    } catch (e: Exception) {
                        rethrowUnlessCatalogLoadTimeout(e)
                        if (shouldApplyCatalogRequestResult(isActive, currentCatalogLoadGeneration(), requestGeneration)) {
                            // Told also when a part of the list came first: the rest of it is missing.
                            resultMessage = buildCatalogRefreshFailureMessage()
                            // A refresh pressed during the first load cancelled that load: with nothing shown yet, the
                            // failure is the screen's state, not only a snackbar (re-audit M28: it stayed loading forever).
                            if (currentCatalogUiState() is CatalogUiState.Loading) {
                                setCatalogUiState(CatalogUiState.Error(buildCatalogLoadFailureMessage(e)))
                            }
                        }
                    } finally {
                        finishIfStillThis(runningJob)
                    }
                    resultMessage?.let { showSnackbar(it) }
                }
            )
        },
        runPastThreadSearch = runPastThreadSearch@{ query, scope ->
            val normalizedQuery = normalizePastThreadSearchQuery(query)
            val currentRuntime = currentPastSearchRuntimeState()
            val requestGeneration = nextCatalogRequestGeneration(currentRuntime.generation)
            currentRuntime.job?.cancel()
            setPastSearchRuntimeState(
                currentRuntime.copy(
                    state = ArchiveSearchState.Loading,
                    generation = requestGeneration,
                    job = null
                )
            )
            setPastSearchRuntimeState(
                coroutineScope.launch {
                    val runningJob = coroutineContext[Job]
                    try {
                        val shown = run {
                            val directItems = buildDirectArchiveSearchItems(normalizedQuery, scope)
                            when {
                                normalizedQuery.isBlank() -> ArchiveSearchState.Success(emptyList(), null)
                                httpClient != null -> catalogArchiveSearchStateOf(searchPastThreads(
                                    httpClient, archiveSearchJson, normalizedQuery, scope, ArchiveSources.Usual
                                ))
                                directItems.isNotEmpty() -> ArchiveSearchState.Success(directItems, null)
                                else -> throw IllegalStateException(
                                    buildCatalogPastThreadSearchClientUnavailableMessage()
                                )
                            }
                        }
                        if (!shouldApplyCatalogRequestResult(isActive, currentPastSearchRuntimeState().generation, requestGeneration)) {
                            return@launch
                        }
                        setPastSearchRuntimeState(currentPastSearchRuntimeState().copy(state = shown))
                    } catch (error: Throwable) {
                        // A timeout inside the search (withTimeout, a client
                        // timeout surfacing as CancellationException) must end
                        // as an error; only a cancellation of this job is rethrown.
                        if (error is CancellationException && !isActive) throw error
                        if (shouldApplyCatalogRequestResult(isActive, currentPastSearchRuntimeState().generation, requestGeneration)) {
                            setPastSearchRuntimeState(
                                currentPastSearchRuntimeState().copy(
                                    state = ArchiveSearchState.Error(buildCatalogPastThreadSearchFailureMessage(error))
                                )
                            )
                        }
                    } finally {
                        val latestRuntime = currentPastSearchRuntimeState()
                        // Never leave this request's spinner behind (e.g. when the
                        // job was cancelled by something other than a newer search).
                        if (latestRuntime.generation == requestGeneration &&
                            latestRuntime.state is ArchiveSearchState.Loading
                        ) {
                            setPastSearchRuntimeState(
                                latestRuntime.copy(
                                    state = ArchiveSearchState.Error(buildCatalogPastThreadSearchInterruptedMessage())
                                )
                            )
                        }
                        if (runningJob != null && currentPastSearchRuntimeState().job == runningJob) {
                            setPastSearchRuntimeState(
                                currentPastSearchRuntimeState().copy(job = null)
                            )
                        }
                    }
                }.let { job ->
                    currentPastSearchRuntimeState().copy(job = job)
                }
            )
            true
        }
    )
}

/** Every field of the new-thread form, for [com.valoser.futacha.shared.ui.board.SentPostContent]. */
internal fun createThreadSentContent(
    draft: CreateThreadDraft,
    image: com.valoser.futacha.shared.util.SanitizedAttachment?,
    pending: ImageData?,
): com.valoser.futacha.shared.ui.board.SentPostContent =
    com.valoser.futacha.shared.ui.board.SentPostContent(draft.name, draft.email, draft.title, draft.comment, draft.password, image?.image, pending)
