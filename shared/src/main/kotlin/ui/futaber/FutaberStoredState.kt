package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.listFilesOrNothing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.valoser.futacha.shared.site.stableCompatHash
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.state.classicstore.CLASSIC_POST_ATTACHMENT_DIRECTORY
import com.valoser.futacha.shared.state.classicstore.classicPostAttachmentContainer
import com.valoser.futacha.shared.state.classicstore.deleteCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.KeptDraftPicture
import com.valoser.futacha.shared.state.classicstore.readKeptDraftPicture
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.classic.futaber.futaberStoredBoardIndex
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey

/*
 * The B3 batch of the mode parity work (docs/mode-feature-parity-plan-2026-10-12.md §5.3, docs/mode-data-contract-2026-10-12.md
 * D3 and §4.3):
 *  - M3: this mode's own lists (tabs, favourites, posts seen, drafts) name an official board by the key the other modes use
 *    (a hash of its canonical address) instead of the board's id in the board list, which depends on the order the boards
 *    were added and so differs after a restore or on another device. Both are read; only the new one is written, so an older
 *    value moves over with the next change. A board that is not an official one (the tutorial board) keeps its id.
 *    The screens keep working with the board ids; the translation is done where the lists are read and written.
 *  - P07: with the extension "下書きに添付も残す" on (off by default) the draft also keeps its attachment: the bytes go to a
 *    private file (the same place and form としあき(仮) keeps its draft attachments in), the draft notes where.
 */

private const val FUTABER_STORED_STATE_TAG = "FutaberStoredState"

// ---- M3: the board part of the keys ----

/** The board id written into this mode's lists: the shared key of an official board, else the board's own id. */
internal fun futaberStoredBoardId(board: BoardSummary): String = futaberNgScopeKey(board) ?: board.id

private fun storedIdsOf(boards: List<BoardSummary>): Map<String, String> =
    boards.associate { it.id to futaberStoredBoardId(it) }

/** The stored text for [keys]: official boards by their shared key. */
internal fun futaberTabsToStore(keys: List<FutaberTabKey>, boards: List<BoardSummary>): String {
    val stored = storedIdsOf(boards)
    return encodeFutaberTabs(keys.map { key -> FutaberTabKey(stored[key.boardId] ?: key.boardId, key.threadId) }.distinct())
}

internal fun futaberFavoritesFromStore(stored: String?, boards: List<BoardSummary>): List<FutaberFavorite> {
    val index = futaberStoredBoardIndex(boards)
    return decodeFutaberFavorites(stored).map { favorite ->
        index[favorite.boardId]?.let { favorite.copy(boardId = it) } ?: favorite
    }.distinctBy { it.key }
}

internal fun futaberFavoritesToStore(favorites: List<FutaberFavorite>, boards: List<BoardSummary>): String {
    val stored = storedIdsOf(boards)
    return encodeFutaberFavorites(
        favorites.map { favorite -> stored[favorite.boardId]?.let { favorite.copy(boardId = it) } ?: favorite }.distinctBy { it.key }
    )
}

/** The ids a board's records may be stored under: its own id (older values) and its shared key. */
private fun storedIdsFor(board: BoardSummary): Set<String> = setOf(board.id, futaberStoredBoardId(board))

/** The posts seen the last time the thread was left, whichever form of the board id the record has. */
internal fun futaberSeenBoundaryForBoard(stored: String?, board: BoardSummary, threadId: String): FutaberSeenCount? {
    val ids = storedIdsFor(board)
    return decodeFutaberSeenCounts(stored).lastOrNull { it.boardId in ids && it.threadId == threadId }
}

internal fun futaberSeenCountForBoard(stored: String?, board: BoardSummary, threadId: String): Int? {
    val ids = storedIdsFor(board)
    return decodeFutaberSeenCounts(stored).lastOrNull { it.boardId in ids && it.threadId == threadId }?.seen
}

/**
 * The stored value after the thread was left with [seen] posts on screen, written under the board's stored id (an older
 * record of the thread under the board's own id goes); null when nothing needs writing.
 */
internal fun futaberSeenCountsAfterForBoard(stored: String?, board: BoardSummary, threadId: String, seen: Int, lastPostId: String? = null): String? {
    if (seen <= 0 || threadId.isBlank()) return null
    val storedId = futaberStoredBoardId(board)
    val ids = storedIdsFor(board)
    val current = decodeFutaberSeenCounts(stored)
    val matching = current.filter { it.boardId in ids && it.threadId == threadId }
    val last = current.lastOrNull()
    if (matching.size == 1 && last == matching[0] && last.boardId == storedId && last.seen == seen && (lastPostId == null || last.lastPostId == lastPostId)) return null
    return encodeFutaberSeenCounts(current.filterNot { it.boardId in ids && it.threadId == threadId } + FutaberSeenCount(storedId, threadId, seen, lastPostId ?: matching.lastOrNull()?.takeIf { it.seen == seen }?.lastPostId))
}

/** The key the draft of [target] is written under. */
internal fun futaberDraftStoreKey(target: FutaberPostTarget, boards: List<BoardSummary>): String {
    val boardId = boards.firstOrNull { it.id == target.boardId }?.let(::futaberStoredBoardId) ?: target.boardId
    return when (target) {
        is FutaberPostTarget.Reply -> "r:$boardId:${target.threadId}"
        is FutaberPostTarget.CreateThread -> "c:$boardId"
    }
}

/** The keys the draft of [target] may be stored under: the new one first, then the older form. */
internal fun futaberDraftStoreKeys(target: FutaberPostTarget, boards: List<BoardSummary>): List<String> =
    listOf(futaberDraftStoreKey(target, boards), target.draftKey).distinct()

/** The draft of [target] under either key (the latest one when both are there). */
internal fun futaberDraftForTarget(drafts: List<FutaberDraft>, target: FutaberPostTarget, boards: List<BoardSummary>): FutaberDraft? {
    val keys = futaberDraftStoreKeys(target, boards)
    return drafts.filter { it.key in keys }.maxByOrNull { it.updatedAt }
}

/** [drafts] after [target]'s post went with [sent]: its draft goes unless it was written since. */
internal fun futaberDiscardSentDraft(
    drafts: List<FutaberDraft>,
    target: FutaberPostTarget,
    boards: List<BoardSummary>,
    sent: com.valoser.futacha.shared.ui.picker.SentText,
): List<FutaberDraft> {
    val keys = futaberDraftStoreKeys(target, boards)
    return drafts.filterNot { it.key in keys && sent.covers(it.subject, it.comment, it.updatedAt) }
}

/** [drafts] without any draft of [target] (it was thrown away, or another takes its place). */
internal fun futaberDiscardDraft(drafts: List<FutaberDraft>, target: FutaberPostTarget, boards: List<BoardSummary>): List<FutaberDraft> {
    val keys = futaberDraftStoreKeys(target, boards)
    return drafts.filterNot { it.key in keys }
}

/** [drafts] after the text of [target] changed; the attachment noted for it stays, and an older-key entry moves over. */
internal fun futaberDraftsWithText(
    drafts: List<FutaberDraft>,
    target: FutaberPostTarget,
    boards: List<BoardSummary>,
    subject: String,
    comment: String,
    nowEpochMillis: Long
): List<FutaberDraft> {
    val existing = futaberDraftForTarget(drafts, target, boards)
    // Opening the writing, or a save of the same text, changes nothing, not even the time: a newer draft another mode
    // left must not lose to this one only because the form was opened here.
    if (existing != null && existing.key == futaberDraftStoreKey(target, boards) && existing.subject == subject && existing.comment == comment) {
        return drafts
    }
    val draft = FutaberDraft(
        key = futaberDraftStoreKey(target, boards),
        subject = subject,
        comment = comment,
        updatedAt = nowEpochMillis,
        attachmentLocator = existing?.attachmentLocator,
        attachmentIsHandwriting = existing?.attachmentIsHandwriting ?: false
    )
    return futaberUpsertDraft(futaberDiscardDraft(drafts, target, boards), draft)
}

/** [drafts] after the attachment of [target] changed ([locator] null = none). A missing draft with no file stays missing. */
internal fun futaberDraftsWithAttachment(
    drafts: List<FutaberDraft>,
    target: FutaberPostTarget,
    boards: List<BoardSummary>,
    locator: String?,
    isHandwriting: Boolean,
    nowEpochMillis: Long
): List<FutaberDraft> {
    val existing = futaberDraftForTarget(drafts, target, boards)
    if (existing == null && locator == null) return drafts
    if (existing != null && existing.attachmentLocator == locator && existing.attachmentIsHandwriting == (isHandwriting && locator != null)) {
        return drafts
    }
    val draft = (existing ?: FutaberDraft(key = futaberDraftStoreKey(target, boards))).copy(
        key = futaberDraftStoreKey(target, boards),
        updatedAt = nowEpochMillis,
        attachmentLocator = locator,
        attachmentIsHandwriting = isHandwriting && locator != null
    )
    return futaberUpsertDraft(futaberDiscardDraft(drafts, target, boards), draft)
}

/** Every draft without its attachment (the extension was turned off); a draft that kept only a file goes. */
internal fun futaberDraftsWithoutAttachments(drafts: List<FutaberDraft>): List<FutaberDraft> =
    drafts.map { it.copy(attachmentLocator = null, attachmentIsHandwriting = false) }.filterNot { it.isEmpty }

/** The owner name the draft files are made under: their folders all begin with its hash, so only those are ever deleted. */
internal const val FUTABER_DRAFT_ATTACHMENT_OWNER = "futaber-draft"

/** Whether [locator] is a draft file this mode made (a file of としあき(仮)'s drafts is never touched). */
internal fun futaberOwnsDraftAttachment(locator: String): Boolean {
    val container = classicPostAttachmentContainer(locator) ?: return false
    return container.substringAfterLast('/').startsWith(stableCompatHash(FUTABER_DRAFT_ATTACHMENT_OWNER) + "-")
}

/** The files [before] noted that [after] no longer does: a draft was sent, cleared, pushed out or got another file. */
internal fun futaberDroppedDraftLocators(before: List<FutaberDraft>, after: List<FutaberDraft>): Set<String> {
    val kept = after.mapNotNullTo(HashSet()) { it.attachmentLocator }
    return before.mapNotNullTo(LinkedHashSet()) { it.attachmentLocator }
        .filterTo(LinkedHashSet()) { it !in kept && futaberOwnsDraftAttachment(it) }
}

/**
 * The stored drafts would pass [FUTABER_DRAFT_STORE_MAX_CHARS]: the change is refused whole, the editor tells the person
 * ([FUTABER_DRAFT_NOT_SAVED_NOTICE]) and calls its not-saved action. A change that makes them smaller still goes.
 */
internal class FutaberDraftsFullException : FutaberListFullException("the stored drafts are full", FUTABER_DRAFT_NOT_SAVED_NOTICE)

/**
 * A list the person keeps (drafts, favourites, the pasteboard) has no room for a change: the change is refused whole and
 * [notice] is shown. The oldest rows never make room by themselves: they went, with their pictures, without a word.
 */
internal sealed class FutaberListFullException(message: String, val notice: String) : IllegalStateException(message)

internal class FutaberFavoritesFullException : FutaberListFullException("the stored favourites are full", FUTABER_FAVORITES_FULL_NOTICE)

internal class FutaberPasteboardFullException : FutaberListFullException("the stored pasteboard is full", FUTABER_PASTEBOARD_FULL_NOTICE)

internal class FutaberPasteTextTooLongException :
    FutaberListFullException("the text is longer than a pasteboard row", FUTABER_PASTE_TEXT_TOO_LONG_NOTICE)

internal const val FUTABER_PASTE_TEXT_TOO_LONG_NOTICE =
    "文章が長すぎるため、ペーストボードに保存できませんでした（${FUTABER_PASTEBOARD_MAX_TEXT_CHARS}文字まで）"
internal const val FUTABER_FAVORITES_FULL_NOTICE = "お気に入りがいっぱいのため、変更できませんでした。いらないお気に入りを消してください"
internal const val FUTABER_PASTEBOARD_FULL_NOTICE = "ペーストボードがいっぱいのため、変更できませんでした。いらない項目を消してください"

/**
 * Changes the stored drafts by [transform] (applied to the value stored at that moment) and deletes the files of the
 * drafts that no longer note them. Nothing is written when nothing changed. The files go only once the drafts are saved
 * ([editPreference] calls its last argument then): if the save fails, the drafts still note them (audit M14; they used to
 * be deleted before the save, and a failed save left drafts pointing at files that were gone).
 */
internal fun futaberEditDrafts(
    editPreference: (key: String, transform: com.valoser.futacha.shared.classic.StoredEdit, afterSaved: () -> Unit, afterNotSaved: () -> Unit) -> Unit,
    onDropped: (Set<String>) -> Unit,
    onNotSaved: () -> Unit = {},
    /** The drafts hold the change now: written, or already as asked (nothing to write). Not called when refused or failed. */
    onStored: () -> Unit = {},
    transform: (List<FutaberDraft>) -> List<FutaberDraft>
) {
    var dropped: Set<String> = emptySet()
    editPreference(FutaberPreferenceKeys.DRAFTS, { stored ->
        val read = readFutaberDrafts(stored)
        val before = read.items
        val after = transform(before)
        if (after == before) {
            onStored()
            return@editPreference null
        }
        val encoded = encodeFutaberDrafts(after)
        // Past the limit the whole change is refused (nothing cut, nothing pushed out) and the caller is told.
        if (encoded.length > FUTABER_DRAFT_STORE_MAX_CHARS && encoded.length > encodeFutaberDrafts(before).length) {
            throw FutaberDraftsFullException()
        }
        dropped = futaberDroppedDraftLocators(before, after)
        com.valoser.futacha.shared.classic.StoredRewrite.from(read, encoded)
    }, {
        if (dropped.isNotEmpty()) onDropped(dropped)
        onStored()
    }, onNotSaved)
}

/**
 * Whether the draft files may be swept now: only while the stored drafts read whole and no unreadable drafts are kept
 * aside. Either may name files that cannot be seen (a cut value can lose a folder's name), so they would be taken for
 * stale; the files stay until the drafts kept aside are gone.
 */
internal suspend fun futaberDraftSweepAllowed(stored: String?, load: suspend (String) -> String?): Boolean =
    readFutaberDrafts(stored) is com.valoser.futacha.shared.classic.StoredListRead.Whole &&
        !com.valoser.futacha.shared.classic.classicHasUnreadableAside(FutaberPreferenceKeys.DRAFTS, load)

/**
 * Deletes this mode's draft folders that no stored draft notes (audit M14: a file written while the drafts could not be
 * saved, or left by a mode switch or the app ending in the middle, stayed for good). Only this mode's folders are looked
 * at (としあき(仮)'s are never touched), and only while [stillIdle] says nothing is attached on the write screen: a file
 * being kept right now would not be noted yet. Returns how many folders went.
 */
internal suspend fun futaberSweepDraftFiles(
    fileSystem: FileSystem,
    drafts: List<FutaberDraft>,
    stillIdle: () -> Boolean,
): Int {
    val noted = drafts.mapNotNullTo(mutableSetOf()) { draft -> draft.attachmentLocator?.let(::classicPostAttachmentContainer)?.substringAfterLast('/') }
    val ownPrefix = stableCompatHash(FUTABER_DRAFT_ATTACHMENT_OWNER) + "-"
    val stale = fileSystem.listFilesOrNothing(CLASSIC_POST_ATTACHMENT_DIRECTORY).filter { it.startsWith(ownPrefix) && it !in noted }
    var removed = 0
    for (folder in stale) {
        if (!stillIdle()) break
        fileSystem.deleteRecursively("$CLASSIC_POST_ATTACHMENT_DIRECTORY/$folder")
            .onSuccess { removed++ }
            .onFailure { Logger.e(FUTABER_STORED_STATE_TAG, "Failed to delete a stale draft attachment", it) }
    }
    return removed
}

/** Told when the file a draft kept could not be read back (deleted by "添付・一時ファイルのクリア", or damaged). */
internal const val FUTABER_DRAFT_ATTACHMENT_LOST_NOTICE = "下書きの添付ファイルを読み込めなかったため、添付が外れました。もう一度選んでください"

/** Told when that file is still kept but could not be read this time. */
internal const val FUTABER_DRAFT_ATTACHMENT_NOT_READ_NOTICE = "下書きの添付ファイルを今は読み込めませんでした。添付は下書きに残しています"

internal const val FUTABER_DRAFT_ATTACHMENT_SAVE_FAILED_NOTICE = "添付を下書きに残せませんでした（書き込みにはそのまま使えます）"

/** Deletes draft files this mode made; a failure is only logged (the file is unreferenced either way). */
internal fun futaberDeleteDraftFiles(scope: CoroutineScope, fileSystem: FileSystem?, locators: Set<String>) {
    if (fileSystem == null || locators.isEmpty()) return
    scope.launch {
        locators.filter(::futaberOwnsDraftAttachment).forEach { locator ->
            try {
                deleteCompatPostAttachment(fileSystem, locator, deleteContainer = true)
                    .onFailure { Logger.e(FUTABER_STORED_STATE_TAG, "Failed to delete a draft attachment", it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_STORED_STATE_TAG, "Failed to delete a draft attachment", error)
            }
        }
    }
}

/** What the sync remembers between its runs: the attachment that is already in the draft. */
@Stable
private class FutaberDraftAttachmentMemory {
    var savedImage: com.valoser.futacha.shared.util.SanitizedAttachment? = null
    var adoptNext: Boolean = false
}

/**
 * Keeps the attachment of the post being written in its draft while [enabled] (the extension "下書きに添付も残す"):
 *  - opening the write screen with no file attached brings the draft's file back, through [FutaberAttachment.offer] so the
 *    board's present limits are checked again;
 *  - a new file is written to a private file and noted in the draft; removing it (or another file) deletes the old one;
 *  - turning the extension off deletes every draft file and the notes of them.
 * The text of the draft is kept by the caller as before.
 */
@Composable
internal fun FutaberDraftAttachmentSync(
    enabled: Boolean,
    fileSystem: FileSystem?,
    scope: CoroutineScope,
    target: FutaberPostTarget?,
    attachment: FutaberAttachment,
    boards: List<BoardSummary>,
    /** The key of the post being written now (read when a file arrives: the screen may have moved on). */
    currentTargetKey: () -> String?,
    /** The limits to check a file brought back against; null when the board is gone (nothing is brought back). */
    capabilitiesFor: (FutaberPostTarget) -> BoardPostingCapabilities?,
    loadDrafts: suspend () -> List<FutaberDraft>,
    editDrafts: ((List<FutaberDraft>) -> List<FutaberDraft>) -> Unit,
    /** As [editDrafts], with what to do when the change could not be saved. */
    editDraftsOrElse: ((List<FutaberDraft>) -> List<FutaberDraft>, () -> Unit) -> Unit,
    /** Notes [target] as the owner of the attached file (after the screen was rebuilt the owner is not known). */
    adoptOwner: (String) -> Unit,
    notify: (String) -> Unit
) {
    val memory = remember { FutaberDraftAttachmentMemory() }
    val latestBoards by rememberUpdatedState(boards)
    val latestEnabled by rememberUpdatedState(enabled)
    LaunchedEffect(enabled) {
        if (!enabled) {
            memory.savedImage = null
            editDrafts(::futaberDraftsWithoutAttachments)
        }
    }
    val latestCapabilitiesFor by rememberUpdatedState(capabilitiesFor)
    val latestCurrentTargetKey by rememberUpdatedState(currentTargetKey)
    val latestEditDrafts by rememberUpdatedState(editDrafts)
    val latestEditDraftsOrElse by rememberUpdatedState(editDraftsOrElse)
    val latestNotify by rememberUpdatedState(notify)
    LaunchedEffect(target?.draftKey, enabled, fileSystem) {
        val writing = target ?: return@LaunchedEffect
        if (!enabled || fileSystem == null) return@LaunchedEffect
        adoptOwner(writing.draftKey)
        if (attachment.image == null && !attachment.processing) {
            // Asked for before the reads: a file chosen or taken off meanwhile is newer than the draft's. The app's own
            // step: a file chosen before the app ended is newer than the draft's too.
            val request = attachment.work.askForTheForm()
            val draft = try {
                futaberDraftForTarget(loadDrafts(), writing, latestBoards)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Logger.e(FUTABER_STORED_STATE_TAG, "Failed to read the drafts", error)
                null
            }
            val locator = draft?.attachmentLocator
            if (locator != null) {
                val loaded = readKeptDraftPicture(fileSystem, locator)
                val capabilities = latestCapabilitiesFor(writing)
                if (capabilities != null) when (loaded) {
                    is KeptDraftPicture.Whole -> {
                        // Checked again against what the board allows now (size, formats, replies with files).
                        val kept = loaded.image.copy(isHandwriting = draft.attachmentIsHandwriting)
                        com.valoser.futacha.shared.util.rememberReadBack(kept)
                        if (attachment.work.isLatest(request)) memory.adoptNext = true
                        attachment.offer(kept, capabilities, writing is FutaberPostTarget.Reply, request)
                    }
                    KeptDraftPicture.Gone -> {
                        latestNotify(FUTABER_DRAFT_ATTACHMENT_LOST_NOTICE)
                        latestEditDrafts { futaberDraftsWithAttachment(it, writing, latestBoards, null, false, now()) }
                    }
                    // The draft keeps the file: it is offered again the next time this draft is opened.
                    is KeptDraftPicture.NotRead -> {
                        Logger.e(FUTABER_STORED_STATE_TAG, "A draft attachment could not be read back; the draft keeps it", loaded.cause)
                        latestNotify(FUTABER_DRAFT_ATTACHMENT_NOT_READ_NOTICE)
                    }
                }
            }
        }
        snapshotFlow { attachment.image to attachment.processing }.collect { (image, processing) ->
            if (processing) return@collect
            // The screen moved on to another post (its file was just cleared): that is not a change of this draft's file.
            if (latestCurrentTargetKey() != writing.draftKey) return@collect
            if (image != null && image === memory.savedImage) return@collect
            if (image != null && memory.adoptNext) {
                // The file just brought back from the draft: it is the one the draft notes already.
                memory.adoptNext = false
                memory.savedImage = image
                return@collect
            }
            memory.adoptNext = false
            val shownBefore = memory.savedImage
            memory.savedImage = image
            if (image == null) {
                // Only a file that was shown can have been taken off: none at the start is one that was not brought back
                // (not read, refused by the board's limits, waiting for an answer), and the draft keeps that one.
                if (shownBefore != null && attachment.pendingCompression == null) {
                    latestEditDrafts { futaberDraftsWithAttachment(it, writing, latestBoards, null, false, now()) }
                }
                return@collect
            }
            // Written outside this effect, so leaving the screen does not cut the file in half; whether it is still wanted
            // is checked when it is written.
            scope.launch {
                val locator = try {
                    persistCompatPostAttachment(fileSystem, FUTABER_DRAFT_ATTACHMENT_OWNER, image.image).getOrThrow()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Logger.e(FUTABER_STORED_STATE_TAG, "Failed to keep the attachment with the draft", error)
                    // Not kept: the same picture offered again is written again.
                    if (memory.savedImage === image) memory.savedImage = null
                    latestNotify(FUTABER_DRAFT_ATTACHMENT_SAVE_FAILED_NOTICE)
                    return@launch
                }
                // Still the attached file (the screen may have been closed meanwhile: the file is kept for when it opens
                // again). Another post, a sent post or another file took its place: it is not needed.
                // The extension was turned off meanwhile (its drafts were just cleared of files): the file is not needed either
                // (audit M15: it used to be noted again after the clearing).
                if (attachment.image !== image || !latestEnabled) {
                    futaberDeleteDraftFiles(scope, fileSystem, setOf(locator))
                    return@launch
                }
                // Checked again inside the edit, which runs in order with the others (audit M15: a post sent between the check
                // above and this write discarded its draft, and the write then made a draft with the file again).
                latestEditDraftsOrElse({ drafts ->
                    if (attachment.image === image && latestEnabled) {
                        futaberDraftsWithAttachment(drafts, writing, latestBoards, locator, image.isHandwriting, now())
                    } else {
                        futaberDeleteDraftFiles(scope, fileSystem, setOf(locator))
                        drafts
                    }
                }) {
                    // The draft could not note the file: the file written for it goes (no draft names it, and the clean-up
                    // at the start may be held), and the same picture is written again the next time it is offered (it
                    // was taken as kept and skipped). A newer picture's state is left as it is.
                    futaberDeleteDraftFiles(scope, fileSystem, setOf(locator))
                    if (memory.savedImage === image) memory.savedImage = null
                    latestNotify(FUTABER_DRAFT_ATTACHMENT_SAVE_FAILED_NOTICE)
                }
            }
        }
    }
}

@OptIn(kotlin.time.ExperimentalTime::class)
private fun now(): Long = Clock.System.now().toEpochMilliseconds()
