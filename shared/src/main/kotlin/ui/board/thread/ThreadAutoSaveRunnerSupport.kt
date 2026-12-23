package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.service.SeededAutoSave
import com.valoser.futacha.shared.service.AutoSavePage
import com.valoser.futacha.shared.repository.IndexedAutoSave
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.service.AutoSaveNetworkPolicy
import com.valoser.futacha.shared.repository.AutoSaveRetentionRegistry
import com.valoser.futacha.shared.service.RawHtmlSaveOptions
import com.valoser.futacha.shared.service.ThreadSaveStorageOptions
import com.valoser.futacha.shared.service.ThreadSaveLimits
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.repository.buildThreadStorageLockKey
import com.valoser.futacha.shared.service.withIndexedSeedStorageLock
import kotlinx.coroutines.CancellationException
private const val THREAD_AUTO_SAVE_MAX_MEDIA_ITEMS = 1_200
private const val THREAD_AUTO_SAVE_MAX_DURATION_MS = 180_000L
private const val THREAD_AUTO_SAVE_MAX_PARALLEL_DOWNLOADS = 2
private const val THREAD_AUTO_SAVE_MEDIA_START_DELAY_MS = 2_000L

internal data class ThreadAutoSaveRunnerConfig(
    val threadId: String,
    val boardId: String,
    val boardName: String,
    val boardUrl: String,
    val title: String,
    val expiresAtLabel: String?,
    val posts: List<Post>,
    val isTruncated: Boolean,
    val truncationReason: String?,
    val previousTimestampMillis: Long,
    val attemptStartedAtMillis: Long,
    val completionTimestampMillis: Long
)

internal fun buildThreadAutoSaveRunnerConfig(
    threadId: String,
    boardId: String,
    boardName: String,
    boardUrl: String,
    title: String,
    expiresAtLabel: String?,
    posts: List<Post>,
    isTruncated: Boolean,
    truncationReason: String?,
    previousTimestampMillis: Long,
    attemptStartedAtMillis: Long,
    completionTimestampMillis: Long
): ThreadAutoSaveRunnerConfig {
    return ThreadAutoSaveRunnerConfig(
        threadId = threadId,
        boardId = boardId,
        boardName = boardName,
        boardUrl = boardUrl,
        title = title,
        expiresAtLabel = expiresAtLabel,
        posts = posts,
        isTruncated = isTruncated,
        truncationReason = truncationReason,
        previousTimestampMillis = previousTimestampMillis,
        attemptStartedAtMillis = attemptStartedAtMillis,
        completionTimestampMillis = completionTimestampMillis
    )
}

internal data class ThreadAutoSaveRunResult(
    val completionState: ThreadAutoSaveCompletionState
)

internal data class ThreadAutoSaveRunnerCallbacks(
    /** Saves; the second argument gets the first record, the third runs once the final record is written (whenWritten). */
    val saveThread: suspend (ThreadAutoSaveRunnerConfig, suspend (SavedThread) -> Unit, suspend (SavedThread) -> Unit) -> Result<SavedThread>
)

// The auto-save is no request of the person: it runs while the thread is open and the screen stops it when left (a stop
// before the save's commit point leaves the earlier copy, as the save keeps a record). So it stays on the screen's scope.
@Suppress("WorkOutlivingTheScreen")
internal fun buildThreadAutoSaveRunnerCallbacks(
    saveService: ThreadSaveService,
    /**
     * The indexed auto-save of the thread (no default: without it a page cut short could be written over a fuller
     * save). When a background run replaced the stable folder with a newer generation, that generation seeds this save
     * instead of every file being downloaded again.
     */
    resolveIndexedAutoSave: suspend (threadId: String, boardId: String) -> IndexedAutoSave?,
    /** Originals and videos only on an unmetered network; thumbnails always. */
    allowsFullMediaDownloads: () -> Boolean = AutoSaveNetworkPolicy::allowsFullMediaDownloads
): ThreadAutoSaveRunnerCallbacks {
    return ThreadAutoSaveRunnerCallbacks(
        saveThread = { config, onInitialSavedThread, whenWritten ->
            val stableStorageId = buildThreadStorageId(config.boardId, config.threadId)
            // The auto-save size cap must not evict the thread being saved (and shown).
            AutoSaveRetentionRegistry.retain(config.threadId, config.boardId) {
                ThreadStorageLockRegistry.withFolderOfAnAutoSave(
                    buildThreadStorageLockKey(
                        storageId = stableStorageId,
                        baseDirectory = AUTO_SAVE_DIRECTORY
                    )
                ) {
                    // The seed is resolved under the locks, so a background run cannot
                    // replace or delete it between resolving and seeding (G-21).
                    withIndexedSeedStorageLock(
                        resolveIndexed = { resolveIndexedAutoSave(config.threadId, config.boardId) },
                        stableStorageId = stableStorageId,
                        page = AutoSavePage(config.posts.size, config.isTruncated),
                    ) { seedStorageId ->
                        saveService.saveThread(
                            threadId = config.threadId,
                            boardId = config.boardId,
                            boardName = config.boardName,
                            boardUrl = config.boardUrl,
                            title = config.title,
                            expiresAtLabel = config.expiresAtLabel,
                            posts = config.posts,
                            isTruncated = config.isTruncated,
                            truncationReason = config.truncationReason,
                            baseDirectory = AUTO_SAVE_DIRECTORY,
                            writeMetadata = true,
                            rawHtmlOptions = RawHtmlSaveOptions(enable = false),
                            limits = ThreadSaveLimits(
                                maxMediaItems = THREAD_AUTO_SAVE_MAX_MEDIA_ITEMS,
                                maxSaveDurationMs = THREAD_AUTO_SAVE_MAX_DURATION_MS,
                                maxParallelDownloads = THREAD_AUTO_SAVE_MAX_PARALLEL_DOWNLOADS,
                                mediaDownloadStartDelayMs = THREAD_AUTO_SAVE_MEDIA_START_DELAY_MS,
                                downloadFullMedia = allowsFullMediaDownloads()
                            ),
                            storageOptions = ThreadSaveStorageOptions(
                                storageIdOverride = stableStorageId,
                                clearExistingOutput = false,
                                reuseExistingMedia = true,
                                pruneUnreferencedExistingMedia = true,
                                seedFromStorageId = seedStorageId
                            ),
                            writeInitialMetadataBeforeMedia = false,
                            onInitialSavedThread = onInitialSavedThread,
                            // Only noted here: the index is written after the folder's storage lock is let go (it can
                            // take other folders' locks to make room).
                            whenWritten = whenWritten
                        )
                    }.let { seeded ->
                        when (seeded) {
                            is SeededAutoSave.Ran -> seeded.value
                            SeededAutoSave.KeptFullerSave -> Result.failure(ThreadAutoSaveKeptFullerSaveException())
                        }
                    }
                }
            }
        }
    )
}

/** A media reference that is not a remote URL: a saved file or content URI of a local copy. */
internal fun isLocalThreadMediaReference(url: String?): Boolean {
    val value = url?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (value.startsWith("//")) return false
    return !value.startsWith("http://", ignoreCase = true) && !value.startsWith("https://", ignoreCase = true)
}

internal fun threadPostsReferenceLocalMedia(posts: List<Post>): Boolean {
    return posts.any { isLocalThreadMediaReference(it.imageUrl) || isLocalThreadMediaReference(it.thumbnailUrl) }
}

/** Not saved: the page was cut short and the indexed save holds more posts (SeededAutoSave.KeptFullerSave). */
internal class ThreadAutoSaveKeptFullerSaveException :
    IllegalStateException("Auto-save skipped: the page was cut short and the saved copy holds more posts")

internal class ThreadAutoSaveLocalCopyException :
    IllegalStateException("Auto-save skipped: the page references local media of a saved copy")

internal suspend fun performThreadAutoSave(
    config: ThreadAutoSaveRunnerConfig,
    callbacks: ThreadAutoSaveRunnerCallbacks,
    onInitialSavedThread: suspend (SavedThread) -> Unit = {},
    whenWritten: suspend (SavedThread) -> Unit = {}
): ThreadAutoSaveRunResult {
    // A page built from a local copy lists saved file paths as its media. Saving
    // it would request those paths as URLs, fail, and prune the saved files.
    val saveResult = if (threadPostsReferenceLocalMedia(config.posts)) {
        Result.failure(ThreadAutoSaveLocalCopyException())
    } else try {
        callbacks.saveThread(config, onInitialSavedThread, whenWritten)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Result.failure(error)
    }
    return ThreadAutoSaveRunResult(
        completionState = resolveThreadAutoSaveCompletionState(
            threadId = config.threadId,
            saveResult = saveResult,
            previousTimestampMillis = config.previousTimestampMillis,
            attemptStartedAtMillis = config.attemptStartedAtMillis,
            completionTimestampMillis = config.completionTimestampMillis
        )
    )
}
