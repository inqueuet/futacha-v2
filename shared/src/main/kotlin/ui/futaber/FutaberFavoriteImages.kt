@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.service.RawHtmlSaveOptions
import com.valoser.futacha.shared.service.ThreadSaveLimits
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.service.ThreadSaveStorageOptions
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.util.Logger

/*
 * L-B12 (M14): when a thread is added to the favourites futaber asks 「画像をダウンロードしますか？」 and keeps the pictures
 * until the favourite is taken away. They are kept with the thread-saving code the app already has, in a folder of their own
 * (not the person's save folder, not in the settings backup: it is under `private/`), one folder per thread.
 */

internal const val FUTABER_FAVORITE_IMAGES_DIRECTORY = "private/futaber_favorites"

/** What the person chose in the alert. */
internal enum class FutaberFavoriteImageChoice { None, Thumbnails, Full }

/** The folder of one thread's pictures (the same name the thread-saving code gives its folder). */
internal fun futaberFavoriteImagesFolder(boardId: String, threadId: String): String =
    "$FUTABER_FAVORITE_IMAGES_DIRECTORY/${buildThreadStorageId(boardId, threadId)}"

/** [posts] as they are saved for [choice]: thumbnails only drops the originals; nothing drops both. */
internal fun futaberFavoriteSavePosts(posts: List<Post>, choice: FutaberFavoriteImageChoice): List<Post> = when (choice) {
    FutaberFavoriteImageChoice.Full -> posts
    FutaberFavoriteImageChoice.Thumbnails -> posts.map { it.copy(imageUrl = null) }
    FutaberFavoriteImageChoice.None -> posts.map { it.copy(imageUrl = null, thumbnailUrl = null) }
}

/** Whether the alert is worth asking: some post has a picture to keep. */
internal fun futaberFavoriteHasImages(posts: List<Post>): Boolean = posts.any { !it.thumbnailUrl.isNullOrBlank() || !it.imageUrl.isNullOrBlank() }

/**
 * Saves the pictures of the thread for [choice]; a failure is returned, not thrown (a favourite is kept either way).
 * Gives how many pictures could not be kept (0: all of them, or none to keep). When none of them could be kept, it is a
 * failure (it used to be taken as done, and nothing was said).
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun futaberSaveFavoriteImages(
    httpClient: FutachaHttp,
    fileSystem: FileSystem,
    boardId: String,
    boardName: String,
    boardUrl: String,
    threadId: String,
    title: String,
    posts: List<Post>,
    choice: FutaberFavoriteImageChoice
): Result<Int> {
    // One folder is written by one save at a time, and never while it is being removed: a favourite taken off and put
    // back at once does not have its new pictures removed by the old removal.
    if (choice == FutaberFavoriteImageChoice.None) return Result.success(0)
    futaberFavoriteFoldersMadeThisRun.note(buildThreadStorageId(boardId, threadId)) // before the folder is written
    return futaberFavoriteImageWork.withLock(futaberFavoriteImagesFolder(boardId, threadId)) {
        try {
            val savedPosts = futaberFavoriteSavePosts(posts, choice)
            val limits = ThreadSaveLimits(downloadFullMedia = choice == FutaberFavoriteImageChoice.Full)
            // The pictures the save will fetch, counted as it counts them (the same picture in two posts is fetched once).
            val planned = com.valoser.futacha.shared.service.buildThreadSaveMediaDownloadPlan(
                savedPosts, limits.maxMediaItems, boardUrl, limits.downloadFullMedia
            ).totalMediaCount
            ThreadSaveService(httpClient, fileSystem).saveThread(
                threadId = threadId, boardId = boardId, boardName = boardName, boardUrl = boardUrl, title = title,
                expiresAtLabel = null, posts = savedPosts,
                isTruncated = false, // no record is written: only the pictures are kept
                baseSaveLocation = null, baseDirectory = FUTABER_FAVORITE_IMAGES_DIRECTORY, writeMetadata = false,
                rawHtmlOptions = RawHtmlSaveOptions(enable = false, stripExternalResources = true),
                limits = limits,
                storageOptions = ThreadSaveStorageOptions(storageIdOverride = buildThreadStorageId(boardId, threadId)),
                // Nothing follows the save: the pictures are the result, with no record or index to keep in step.
                whenWritten = {}
            ).mapCatching { saved ->
                // Every picture planned was missed. (The save's own status calls that "partial" when they are all gone
                // from the server, as a fallen thread's posts are still worth keeping; a favourite's pictures are not.)
                if (planned > 0 && saved.incompleteMediaCount >= planned) {
                    throw IllegalStateException("No picture of the favourite could be kept")
                }
                saved.incompleteMediaCount
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        }
    }
}

/**
 * Takes the thread's kept pictures away (the favourite was taken off). Nothing there is not a failure. Runs to the
 * end even when the caller is cancelled (audit 36: the favourite is already gone, so nothing would try again), and a
 * failed delete is logged instead of being ignored. Returns false when the folder could not be removed.
 *
 * The removal is a request of its own on the folder: it stops the saves asked for before it and then, holding the
 * folder's lock, removes only if nothing was asked after it. A favourite put back while this waited keeps its new
 * pictures (the removal used to run last and take them).
 */
@IgnorableReturnValue // clean-up: a folder that could not be removed is logged here, and the sweep at the mode's next start removes it
internal suspend fun futaberDeleteFavoriteImages(fileSystem: FileSystem, boardId: String, threadId: String): Boolean =
    withContext(NonCancellable) {
        val folder = futaberFavoriteImagesFolder(boardId, threadId)
        futaberFavoriteImageWork.withTicket(folder) { removal ->
            removal.stopOlderWork()
            futaberFavoriteImageWork.withLock(folder) {
                if (!removal.isCurrent()) return@withLock true
                val failure = try {
                    if (fileSystem.exists(folder)) fileSystem.deleteRecursively(folder).exceptionOrNull() else null
                } catch (failure: Throwable) {
                    failure
                }
                if (failure != null) Logger.w(FUTABER_FAVORITE_IMAGES_TAG, "Failed to delete the kept favourite pictures: ${failure.message}")
                failure == null
            }
        }
    }

private const val FUTABER_FAVORITE_IMAGES_TAG = "FutaberFavoriteImages"

/** The saves and removals of each favourite's folder (see [KeyedGenerations]). */
internal val futaberFavoriteImageWork = com.valoser.futacha.shared.util.KeyedGenerations<String>()

/**
 * Notes [job] as a save of this thread's pictures, so taking the favourite off stops it (and every other one asked
 * before the removal) before the folder goes. Give a job not started yet ([kotlinx.coroutines.CoroutineStart.LAZY])
 * and start it after this, so there is no moment it runs unnoted.
 */
internal fun futaberTrackFavoriteImageSave(boardId: String, threadId: String, job: kotlinx.coroutines.Job) {
    futaberFavoriteImageWork.track(futaberFavoriteImagesFolder(boardId, threadId), job)
}
