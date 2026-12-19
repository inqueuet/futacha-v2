package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.util.SavedTextFiles
import com.valoser.futacha.shared.util.readBytesWithin
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Path
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.ui.toshiaki.normalizeCompatNgValue
import com.valoser.futacha.shared.ui.toshiaki.fetchDefaultCompatBoardsFromMenu
import com.valoser.futacha.shared.classic.modernBoardsToCompatibility
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.service.toThreadPage
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import kotlinx.coroutines.flow.map
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtEntry
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary
import com.valoser.futacha.shared.ui.futaber.mht.futaberBoardForMht
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.isMockBoard
import com.valoser.futacha.shared.ui.board.thread.requireWritableThreadBoard
import com.valoser.futacha.shared.ui.board.thread.performThreadReplyAction
import com.valoser.futacha.shared.ui.board.thread.performThreadAction
import com.valoser.futacha.shared.ui.board.normalizeDeleteKeyForSubmit
import com.valoser.futacha.shared.ui.board.thread.checkPostingNoticeIfNeeded
import com.valoser.futacha.shared.ui.board.thread.buildThreadReplyActionConfig
import com.valoser.futacha.shared.ui.board.thread.buildThreadReplyActionCallbacks
import com.valoser.futacha.shared.ui.board.thread.buildThreadActionFailureMessage
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDraft
import com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.repository.SavedThreadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.classic.futaber.futaberCompatTabKey
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
import com.valoser.futacha.shared.util.FileSystem

internal fun futaberRegisterNgThreadAction(
    board: BoardSummary?,
    boards: List<BoardSummary>,
    mediaServices: FutaberMediaServices?,
    notify: (String) -> Unit,
    scope: CoroutineScope,
): (CatalogItem) -> Unit {
    return register@{ item ->
        val target = board ?: return@register
        val key = futaberNgScopeKey(target) ?: return@register
        val store = mediaServices?.store ?: return@register
        scope.launch {
            try {
                // The rule belongs to the board in the shared store, which learns of this mode's boards here.
                store.importModernBoards(boards)
                val value = item.threadUrl.trim().normalizeCompatNgValue()
                if (value.isNotEmpty()) {
                    val saved = store.upsertNgRule(
                        ClassicNgRule(
                            id = classicNgRuleId(ClassicNgKind.CATALOG_REFUSE, key, value),
                            kind = ClassicNgKind.CATALOG_REFUSE,
                            scopeKey = key,
                            normalizedValue = value,
                            memo = futaberSafeTake(item.title.orEmpty(), 4),
                            createdAtEpochMillis = Clock.System.now().toEpochMilliseconds()
                        )
                    )
                    // False: the board of the rule is not in the shared store (nothing was written).
                    if (!saved) Logger.e(FUTABER_TAG, "The NG thread rule was not saved: its board is not in the shared store (key=$key)")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to register an NG thread", error)
                notify(FUTABER_STORE_FAILURE_NOTICE)
            }
        }
    }
}

internal fun futaberRegisterNgThreadTargetAction(
    boards: List<BoardSummary>,
    mediaServices: FutaberMediaServices?,
    notify: (String) -> Unit,
    scope: CoroutineScope,
): (FutaberNgThreadTarget) -> Unit {
    return register@{ target ->
        val store = mediaServices?.store ?: return@register
        scope.launch {
            try {
                store.importModernBoards(boards)
                val value = target.threadUrl.normalizeCompatNgValue()
                val saved = store.upsertNgRule(
                    ClassicNgRule(
                        id = classicNgRuleId(ClassicNgKind.CATALOG_REFUSE, target.scopeKey, value),
                        kind = ClassicNgKind.CATALOG_REFUSE,
                        scopeKey = target.scopeKey,
                        normalizedValue = value,
                        memo = "",
                        createdAtEpochMillis = Clock.System.now().toEpochMilliseconds()
                    )
                )
                if (!saved) Logger.e(FUTABER_TAG, "The NG thread rule was not saved: its board is not in the shared store (key=${target.scopeKey})")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to register an NG thread by its address", error)
                notify(FUTABER_STORE_FAILURE_NOTICE)
            }
        }
    }
}

internal fun futaberBulkAddBoardsAction(
    boards: List<BoardSummary>,
    mediaServices: FutaberMediaServices?,
    stateStore: AppStateStore,
): (suspend () -> Result<Int>)? {
    return mediaServices?.httpClient?.let { client ->
        {
            try {
                val discovered = fetchDefaultCompatBoardsFromMenu(client, modernBoardsToCompatibility(boards)).getOrThrow()
                var added = 0
                val saved = stateStore.updateBoards { current ->
                    val next = futaberAddDiscoveredBoards(current, discovered.map { it.name to it.originalUrl })
                    added = next.size - current.size
                    next
                }
                // The count is of the list the change made; when it was not saved, none of them were added.
                if (saved) Result.success(added) else Result.failure(IllegalStateException("The boards were not saved"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Result.failure(error)
            }
        }
    }
}

internal fun futaberEditPreferenceThenAction(
    mediaServices: FutaberMediaServices?,
    notify: (String) -> Unit,
    preferenceMutex: Mutex,
    preferences: Map<String, String>,
    savePreference: (String, String) -> Unit,
    scope: CoroutineScope,
): (key: String, transform: com.valoser.futacha.shared.classic.StoredEdit, afterSaved: () -> Unit, afterNotSaved: () -> Unit) -> Unit {
    return { key, transform, afterSaved, afterNotSaved ->
        val store = mediaServices?.store
        if (store == null) {
            try {
                transform(preferences[key])?.let { savePreference(key, it.value); afterSaved() }
            } catch (full: FutaberDraftsFullException) {
                Logger.e(FUTABER_TAG, "Refused to change $key", full)
                notify(FUTABER_DRAFT_NOT_SAVED_NOTICE)
                afterNotSaved()
            }
        } else scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            try {
                preferenceMutex.withLock {
                    val stored = store.loadPreference(key)
                    transform(stored)?.let { rewrite ->
                        // A stored list that did not read whole (a row that does not decode, a repeat with other
                        // content, a row past the count), as its own read says, is kept aside before it is written
                        // over: what did read goes on, the rest can be recovered. Each different such value has its own
                        // slot; with every slot taken the change is refused.
                        if (stored != null && rewrite.keepsOldAside) {
                            com.valoser.futacha.shared.classic.classicUnreadableAsideSlot(key, stored, store::loadPreference)
                                ?.let { slot -> store.savePreference(slot, stored) }
                        }
                        store.savePreference(key, rewrite.value)
                        afterSaved()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to change $key", error)
                notify(
                    when (error) {
                        is com.valoser.futacha.shared.classic.ClassicUnreadableAsideFullException -> FUTABER_UNREADABLE_ASIDE_FULL_NOTICE
                        is FutaberDraftsFullException -> FUTABER_DRAFT_NOT_SAVED_NOTICE
                        else -> FUTABER_STORE_FAILURE_NOTICE
                    }
                )
                afterNotSaved()
            }
            }
        }
    }
}

internal fun futaberEditPasteboardAction(
    editPreferenceThen: (String, com.valoser.futacha.shared.classic.StoredEdit, () -> Unit, () -> Unit) -> Unit,
    pasteboardFileSystem: FileSystem?,
    files: FutaberPasteboardFiles,
): ((List<FutaberPasteItem>) -> List<FutaberPasteItem>, () -> Unit) -> Unit {
    return { transform, afterNotSaved ->
        var dropped: List<String> = emptyList()
        editPreferenceThen(FutaberPreferenceKeys.PASTEBOARD, { stored ->
            val read = readFutaberPasteboard(stored)
            val before = read.items
            val changed = transform(before)
            if (changed == before) null else {
                val (encoded, pushedOut) = encodeFutaberPasteboard(changed)
                val pushedOutIds = pushedOut.mapTo(HashSet()) { it.id }
                dropped = futaberPasteboardPicturesToDelete(
                    read = read,
                    gone = before.filter { old -> changed.none { it.id == old.id } } + pushedOut,
                    kept = changed.filterNot { it.id in pushedOutIds }
                )
                com.valoser.futacha.shared.classic.StoredRewrite.from(read, encoded)
            }
        }, {
            val fileSystem = pasteboardFileSystem
            val gone = dropped
            // Run to the end even when the screen goes meanwhile: the rows are already gone, and nothing else would
            // ever remove their pictures.
            if (fileSystem != null && gone.isNotEmpty()) files.runToTheEnd("delete the pictures of rows that went") {
                gone.forEach { locator ->
                    try {
                        fileSystem.delete(locator).onFailure { Logger.e(FUTABER_TAG, "Failed to delete a pasteboard picture", it) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        Logger.e(FUTABER_TAG, "Failed to delete a pasteboard picture", error)
                    }
                }
            }
        }, afterNotSaved)
    }
}

// Inline: it runs in the caller's group, as the code it was split from did (RecompositionCountTest counts a function of its own).
@Suppress("NOTHING_TO_INLINE")
@Composable
internal inline fun rememberFutaberPasteboardLink(
    noinline editPasteboard: ((List<FutaberPasteItem>) -> List<FutaberPasteItem>) -> Unit,
    noinline editPasteboardOrElse: ((List<FutaberPasteItem>) -> List<FutaberPasteItem>, () -> Unit) -> Unit,
    noinline notify: (String) -> Unit,
    pasteboardFileSystem: FileSystem?,
    pasteboardItems: List<FutaberPasteItem>,
    files: FutaberPasteboardFiles,
) = run {
    remember(pasteboardItems, pasteboardFileSystem) {
        val fileSystem = pasteboardFileSystem ?: return@remember null
        FutaberPasteboardLink(
            items = pasteboardItems,
            // The kept row shows in the list at once; only a failure is told (a notice would cover the writing's tools).
            onAddText = { text, folder -> editPasteboard { futaberPasteboardWithText(it, text, futaberNewPasteId(), folder) } },
            onAddImage = { image, folder ->
                // Written and listed together, even when the screen goes meanwhile: a picture written but cancelled
                // before its row was stored would stay in the folder with nothing pointing at it.
                files.runToTheEnd("keep a picture") {
                    val id = futaberNewPasteId()
                    val locator = futaberPasteboardImageLocator(id, image.fileName)
                    val written = try {
                        fileSystem.writeBytes(locator, image.bytes)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        Result.failure(error)
                    }
                    written.onSuccess {
                        // A row that could not be saved leaves no picture behind it.
                        editPasteboardOrElse({ futaberPasteboardWithImage(it, locator, image.fileName, id, folder) }) {
                            files.runToTheEnd("delete a picture whose row was not saved") {
                                fileSystem.delete(locator).getOrThrow()
                            }
                        }
                    }.onFailure {
                        Logger.e(FUTABER_TAG, "Failed to keep a pasteboard picture", it)
                        notify(FUTABER_PASTEBOARD_SAVE_FAILED)
                    }
                }
            },
            onRemove = { item -> editPasteboard { futaberPasteboardWithout(it, item.id) } },
            onEdit = editPasteboard,
            onEditOrElse = editPasteboardOrElse,
            loadImage = { item ->
                val locator = item.imageLocator
                if (locator == null || !futaberOwnsPasteboardFile(locator)) {
                    Result.failure(IllegalArgumentException("Not a pasteboard picture"))
                } else fileSystem.readBytesWithin(locator, com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES).map { bytes ->
                    com.valoser.futacha.shared.util.ImageData(bytes, item.imageName.ifBlank { locator.substringAfterLast('/') })
                }
            }
        )
    }
}

internal fun futaberOpenPostAction(
    appPosting: FutaberAppPostState,
    boards: List<BoardSummary>,
    drafts: List<FutaberDraft>,
    mediaServices: FutaberMediaServices?,
    notify: (String) -> Unit,
    postAttachment: FutaberAttachment,
    postCommentRef: StateRef<String>,
    postSubjectRef: StateRef<String>,
    postTargetRef: StateRef<FutaberPostTarget?>,
    quoteModeRef: StateRef<Boolean>,
    scope: CoroutineScope,
): (FutaberPostTarget, String) -> Unit {
    var attachmentOwnerKey by appPosting.attachmentOwnerKeyState
    var postComment by postCommentRef
    var postInFlight by appPosting.postInFlightState
    var postSubject by postSubjectRef
    var postTarget by postTargetRef
    var quoteMode by quoteModeRef
    return open@{ target, quote ->
        // 送信中は、別の宛先の書き込み画面に差し替えない（送っている本文の画面が消え、結果も分からなくなる）。
        if (futaberPostRefusedWhileSending(postInFlight, target)) {
            notify(FUTABER_POST_IN_FLIGHT_NOTICE)
            return@open
        }
        // The text still on the screen wins over the saved draft when the same post is being written (a round trip through
        // quote mode keeps the target, and the draft is saved only a moment after typing stops).
        val start = futaberPostStart(futaberDraftForTarget(drafts, target, boards), target, postTarget, postSubject, postComment)
        postSubject = start.subject
        postComment = futaberAppendQuote(start.comment, quote)
        quoteMode = false
        // A file picked for one post is not carried into another thread's reply.
        if (attachmentOwnerKey != target.draftKey) postAttachment.clear()
        attachmentOwnerKey = target.draftKey
        postTarget = target
        // D-B6 (J5): a draft another mode left for this thread is taken over when this mode has none of its own.
        val sharedStore = mediaServices?.store
        val sharedBoard = (target as? FutaberPostTarget.Reply)?.let { reply -> boards.firstOrNull { it.id == reply.boardId } }
            ?.takeIf { futaberNgScopeKey(it) != null }
        if (sharedStore != null && sharedBoard != null) {
            val ownDraft = futaberDraftForTarget(drafts, target, boards)
            val tabKey = futaberCompatTabKey(sharedBoard, target.threadId)
            scope.launch {
                val shared = try {
                    sharedStore.loadDraft(tabKey)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Logger.e(FUTABER_TAG, "Failed to read the shared draft", error)
                    null
                }
                val adopt = futaberSharedDraftToAdopt(ownDraft, shared, postSubject, postComment)
                if (adopt != null && shared != null && postTarget?.draftKey == target.draftKey) {
                    postSubject = adopt.subject
                    postComment = adopt.comment
                    // The row taken over is this mode's own from now on while no other mode changes it: its edits here
                    // reach it (only its subject and body; the rest the other mode wrote stays).
                    try {
                        futaberClaimSharedDraft(sharedStore, tabKey, shared)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        Logger.e(FUTABER_TAG, "Failed to take over the shared draft", error)
                    }
                }
            }
        }
    }
}

internal fun futaberSendPostNowAction(
    boards: List<BoardSummary>,
    deleteKeyRef: StateRef<String>,
    mockRepository: BoardRepository,
    notify: (String) -> Unit,
    postSettings: FutaberPostSettings,
    repository: BoardRepository,
    stateStore: AppStateStore,
): suspend (FutaberPostTarget, FutaberPostInput) -> Result<String?> {
    val deleteKey by deleteKeyRef
    return send@{ target, input ->
        val targetBoard = boards.firstOrNull { it.id == target.boardId }
            ?: return@send Result.failure(IllegalStateException("板が登録されていません"))
        val repo = if (targetBoard.isMockBoard()) mockRepository else repository
        // Reading or writing the "agreed to the notice" flag can fail like any store access; nothing was sent yet, so it is
        // a plain failure the write screen shows (and keeps the text).
        val noticeAgreed = try {
            checkPostingNoticeIfNeeded(stateStore)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Logger.e(FUTABER_TAG, "Failed to check the posting notice", error)
            return@send Result.failure(IllegalStateException("投稿のご案内を確認できませんでした。もう一度お試しください", error))
        }
        if (!noticeAgreed) {
            return@send Result.failure(IllegalStateException("投稿のご案内に同意すると書き込めます"))
        }
        val password = normalizeDeleteKeyForSubmit(deleteKey)
        val outcome = when (target) {
            is FutaberPostTarget.Reply -> {
                val config = buildThreadReplyActionConfig(
                    boardUrl = targetBoard.url,
                    threadId = target.threadId,
                    draft = ThreadReplyDraft(
                        name = postSettings.name, email = postSettings.email, subject = input.subject,
                        comment = input.comment, password = password, imageData = input.image
                    ),
                    normalizedPassword = password
                )
                performThreadReplyAction(config, buildThreadReplyActionCallbacks(repo))
            }
            is FutaberPostTarget.CreateThread -> performThreadAction {
                requireWritableThreadBoard(targetBoard.url)
                repo.createThread(
                    board = targetBoard.url, name = postSettings.name, email = postSettings.email,
                    subject = input.subject, comment = input.comment, password = password,
                    attachment = input.image, textOnly = input.image == null
                )
            }
        }
        when (outcome) {
            is ThreadActionRunResult.Success -> {
                val posted = outcome.value
                // The post is already out: a failure to note it on this device must not turn the result into a failure
                // (the person would send it again), so it is only told.
                try {
                    if (target is FutaberPostTarget.Reply && !posted.isNullOrBlank()) {
                        // Remembered so "そうだね" and the like know the post is the user's own.
                        stateStore.addSelfPostIdentifier(target.threadId, posted, targetBoard.id)
                    }
                    stateStore.setLastUsedDeleteKey(password)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Logger.e(FUTABER_TAG, "Failed to note a sent post", error)
                    notify(FUTABER_POST_NOTE_FAILED_NOTICE)
                }
                Result.success(posted)
            }
            is ThreadActionRunResult.Failure -> Result.failure(
                IllegalStateException(
                    buildThreadActionFailureMessage(
                        if (target is FutaberPostTarget.Reply) "返信の送信に失敗しました" else "スレッド作成に失敗しました",
                        outcome.error
                    ),
                    outcome.error
                )
            )
        }
    }
}

internal fun futaberSendPostAction(
    appPosting: FutaberAppPostState,
    boards: List<BoardSummary>,
    currentPostTargetRef: StateRef<FutaberPostTarget?>,
    editDrafts: ((List<FutaberDraft>) -> List<FutaberDraft>) -> Unit,
    notify: (String) -> Unit,
    postAttachment: FutaberAttachment,
    postCommentRef: StateRef<String>,
    postSubjectRef: StateRef<String>,
    scope: CoroutineScope,
    sendPostNow: suspend (FutaberPostTarget, FutaberPostInput) -> Result<String?>,
    sharedStore: ClassicStore?,
): suspend (FutaberPostTarget, FutaberPostInput) -> Result<String?> {
    var attachmentOwnerKey by appPosting.attachmentOwnerKeyState
    val currentPostTarget by currentPostTargetRef
    var postComment by postCommentRef
    var postInFlight by appPosting.postInFlightState
    var postSubject by postSubjectRef
    return { target, input ->
        postInFlight = target.draftKey
        futaberSendOutlivingScreen(
            scope = scope,
            send = {
                try {
                    sendPostNow(target, input)
                } finally {
                    postInFlight = null
                }
            },
            screenStillOpen = { currentPostTarget?.draftKey == target.draftKey },
            onSentAway = {
                editDrafts { futaberDiscardDraft(it, target, boards) }
                futaberWithdrawSharedDraft(sharedStore, target, boards)
                // The text and the file still held for this post go too, or they come back in the next reply to the same
                // thread (re-audit L1). Held for another post (opened since), they stay.
                if (futaberHeldTextBelongsTo(attachmentOwnerKey, target)) {
                    SavedTextFiles.forget(postSubject, postComment) // long texts kept apart for the saved state go too
                    postSubject = ""
                    postComment = ""
                    postAttachment.clear()
                }
                notify(FUTABER_POST_SENT_AWAY_NOTICE)
            },
            onFailedAway = { notify(futaberPostFailedAwayNotice(it)) }
        )
    }
}

internal fun futaberOpenRefAction(
    catalogOpener: FutaberCatalogOpener,
    history: List<ThreadHistoryEntry>,
    managePanelOpenRef: StateRef<Boolean>,
    mixIdRef: StateRef<String?>,
    appSaved: FutaberAppSavedState,
    openThreadRef: StateRef<FutaberThreadRef?>,
    preferences: Map<String, String>,
    scope: CoroutineScope,
    selectedBoardIdRef: StateRef<String?>,
    stateStore: AppStateStore,
    writePreference: (String, String) -> Unit,
): (BoardSummary, FutaberThreadRef) -> Unit {
    var managePanelOpen by managePanelOpenRef
    var mixId by mixIdRef
    var offlineView by appSaved.offlineViewState
    var openThread by openThreadRef
    var selectedBoardId by selectedBoardIdRef
    return { target, ref ->
        mixId = null
        catalogOpener.reset()
        val existing = findFutaberHistoryEntry(history, target, ref.threadId)
        selectedBoardId = target.id
        offlineView = null
        // Carries what the history said before this visit (posts seen, reading position).
        // The posts seen when the thread was last left are this mode's own record: the history row's count also moves
        // with background refreshes and the other modes, and would leave nothing marked as new.
        openThread = futaberRefWithHistory(
            ref, existing, futaberSeenCountForBoard(preferences[FutaberPreferenceKeys.SEEN], target, ref.threadId)
        ).copy(seenLastPostId = futaberSeenBoundaryForBoard(preferences[FutaberPreferenceKeys.SEEN], target, ref.threadId)?.lastPostId)
        managePanelOpen = false
        writePreference(FutaberPreferenceKeys.LAST_BOARD_ID, target.id)
        val opened = buildFutaberOpenHistoryEntry(
            existing = existing,
            board = target,
            ref = ref,
            nowEpochMillis = Clock.System.now().toEpochMilliseconds()
        )
        // Asked now: a deletion made before the write below lands wins over it.
        val request = stateStore.askHistoryOpen(opened.threadId, opened.boardId, opened.boardUrl)
        scope.launch {
            try {
                // upsertHistoryEntry only updates a row that exists; opening must also add one. Each outcome is
                // logged by the store; the screen shows the thread whatever was written.
                val _ = stateStore.prependOrReplaceHistoryEntry(opened, request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to record history", error)
            }
        }
    }
}

internal fun futaberOpenSavedAction(
    boards: List<BoardSummary>,
    managePanelOpenRef: StateRef<Boolean>,
    appSaved: FutaberAppSavedState,
    saveLocation: SaveLocation?,
    savedFileSystem: FileSystem?,
    savedRepository: SavedThreadRepository?,
    scope: CoroutineScope,
): (SavedThread) -> Unit {
    var managePanelOpen by managePanelOpenRef
    var offlineView by appSaved.offlineViewState
    var savedNotice by appSaved.savedNoticeState
    return { saved ->
        val target = futaberBoardForSaved(saved, boards)
        val repo = savedRepository
        val fileSystem = savedFileSystem
        if (target != null && repo != null && fileSystem != null) {
            appSaved.openSavedJob?.cancel()
            appSaved.openSavedJob = scope.launch {
            try {
                val metadata = repo.loadThreadMetadata(saved.threadId, saved.boardId).getOrThrow()
                // Every post is converted and the quotes rebuilt: off the main thread, as としあき(仮) does (L101).
                val location = saveLocation
                val page = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
                    metadata.toThreadPage(fileSystem, (location as? SaveLocation.Path)?.path ?: MANUAL_SAVE_DIRECTORY, location)
                }
                offlineView = FutaberOfflineView(target, futaberRefForSaved(saved, target), page)
                managePanelOpen = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_TAG, "Failed to open a saved thread", error)
                savedNotice = futaberFriendlyLoadError(error, "保存したスレッド", "保存したスレッドを開けませんでした")
            }
            }
        }
    }
}

internal fun futaberOpenMhtAction(
    boards: List<BoardSummary>,
    managePanelOpenRef: StateRef<Boolean>,
    appSaved: FutaberAppSavedState,
    mhtLibrary: FutaberMhtLibrary?,
    scope: CoroutineScope,
    thread: FutaberThreadRef?,
): (FutaberMhtEntry) -> Unit {
    var managePanelOpen by managePanelOpenRef
    var mhtBusy by appSaved.mhtBusyState
    var offlineView by appSaved.offlineViewState
    var savedNotice by appSaved.savedNoticeState
    return { entry ->
        val library = mhtLibrary
        // One slot with a saved thread being opened: the later pick wins, the earlier is cancelled (both used to
        // run on and the slower one replaced the screen the user had picked last).
        if (library != null && mhtBusy == null) {
            appSaved.openSavedJob?.cancel()
            appSaved.openSavedJob = scope.launch {
            mhtBusy = "開いています…"
            try {
            library.open(entry)
                .onSuccess { opened ->
                    val target = futaberBoardForMht(opened.thread, boards)
                    offlineView = FutaberOfflineView(
                        target,
                        FutaberThreadRef(target.id, opened.thread.threadId, opened.thread.title, "", opened.page.posts.size),
                        opened.page
                    )
                    managePanelOpen = false
                }
                .onFailure { error ->
                    Logger.e(FUTABER_TAG, "Failed to open an MHT file", error)
                    savedNotice = futaberFriendlyLoadError(error, "MHTファイル", "MHTファイルを開けませんでした")
                }
            } finally {
                mhtBusy = null
            }
            }
        }
    }
}

/** Every slot for a list that did not read whole is taken: the change was refused (nothing was lost). */
internal const val FUTABER_UNREADABLE_ASIDE_FULL_NOTICE =
    "読めなかった保存値が多すぎるため保存できませんでした。設定→拡張機能→「読めなかった保存値」で確かめてください"
