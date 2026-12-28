package com.valoser.futacha.shared.ui.image

import com.valoser.futacha.shared.site.isLargeThumbnailUrl
import com.valoser.futacha.shared.site.smallThumbnailUrl
import com.valoser.futacha.shared.state.room.StoreFactory
import androidx.compose.runtime.*
import coil3.ImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.IMPORTED_HISTORY_DIRECTORY
import com.valoser.futacha.shared.repository.historyThumbnailPath
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.ui.board.historyThumbnailFailureCache
import com.valoser.futacha.shared.ui.board.HistoryThumbnailFailureCache
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.delay

internal val LocalHistoryImageRepositories = staticCompositionLocalOf<List<SavedThreadRepository>> { emptyList() }

@Composable
internal fun rememberHistoryImageRepositories(
    fileSystem: FileSystem?,
    autoSaveRepository: SavedThreadRepository?
): List<SavedThreadRepository> = remember(fileSystem, autoSaveRepository) {
    listOfNotNull(
        autoSaveRepository ?: fileSystem?.let { StoreFactory.savedThreadRepository(it, AUTO_SAVE_DIRECTORY) },
        fileSystem?.let { StoreFactory.savedThreadRepository(it, IMPORTED_HISTORY_DIRECTORY) }
    )
}

private data class HistoryImageCandidate(val url: String, val loader: ImageLoader, val network: Boolean = false)

/** Local saves and both image caches remain usable even while a remote URL is known missing. */
/** The rows crop it to a square of [sizePx]. */
@Composable
internal fun rememberHistoryImagePainter(
    threadId: String,
    boardId: String,
    boardUrl: String,
    thumbnailUrl: String?,
    sizePx: Int,
    savedCopyAvailable: Boolean = false,
    failureCache: HistoryThumbnailFailureCache = historyThumbnailFailureCache,
    catalogImageLoader: ImageLoader? = null
): ViewerImagePainter {
    val repositories = LocalHistoryImageRepositories.current
    val imageLoader = LocalFutachaImageLoader.current
    val catalogLoader = catalogImageLoader ?: imageLoader
    val context = LocalPlatformContext.current
    return key(threadId, boardId, boardUrl, thumbnailUrl, savedCopyAvailable, repositories, imageLoader, catalogLoader) {
        var savedPaths by remember { mutableStateOf<List<String>?>(null) }
        LaunchedEffect(Unit) {
            savedPaths = repositories.mapNotNull { repository ->
                runSuspendCatchingPreservingCancellation {
                    repository.historyThumbnailPath(threadId, boardId, boardUrl)
                }.getOrNull()
            }.distinct()
        }
        val candidates = remember(savedPaths) {
            savedPaths?.let { paths -> buildList {
                paths.forEach { add(HistoryImageCandidate(it, imageLoader)) }
                thumbnailUrl?.takeIf(String::isNotBlank)?.let { url ->
                    add(HistoryImageCandidate(url, imageLoader))
                    if (catalogLoader !== imageLoader) {
                        add(HistoryImageCandidate(url, catalogLoader))
                        // Catalog eco mode stores the smaller /cat/ image under its own URL.
                        if (isLargeThumbnailUrl(url)) add(HistoryImageCandidate(smallThumbnailUrl(url), catalogLoader))
                    }
                    add(HistoryImageCandidate(url, imageLoader, network = true))
                }
            } }.orEmpty()
        }
        var index by remember(candidates) { mutableIntStateOf(0) }
        var networkReady by remember { mutableStateOf(!failureCache.isKnownMissing(thumbnailUrl.orEmpty())) }
        LaunchedEffect(networkReady) {
            if (!networkReady) {
                delay(failureCache.retryAfterMillis(thumbnailUrl.orEmpty()))
                networkReady = true
            }
        }
        val candidate = candidates.getOrNull(index)
        var cacheReady by remember(candidate) {
            mutableStateOf(candidate == null || candidate.loader !is StableImageLoader || candidate.network ||
                !(candidate.url.startsWith("https://") || candidate.url.startsWith("http://")))
        }
        LaunchedEffect(candidate) {
            if (!cacheReady) {
                // Cold start opens the disk cache asynchronously. A premature miss would
                // otherwise bypass an existing image and request a dead remote URL.
                (candidate?.loader as? StableImageLoader)?.awaitDiskCacheInitialization()
                cacheReady = true
            }
        }
        val still = thumbnailStaysStill(candidate?.url, LocalThumbnailGifAnimation.current)
        val request = remember(candidate, sizePx, networkReady, cacheReady, still) {
            candidate?.takeIf { cacheReady && (!it.network || networkReady) }?.let {
                ImageRequest.Builder(context).data(it.url).size(sizePx, sizePx).drawnCropped(true).crossfade(false)
                    .networkCachePolicy(if (it.network) CachePolicy.ENABLED else CachePolicy.DISABLED)
                    .stillPicture(still)
                    .build()
            }
        }
        val image = rememberViewerImagePainter(request, candidate?.loader ?: imageLoader)
        LaunchedEffect(image.state, candidate) {
            val state = image.state
            // Only the error of the request shown: after `index += 1` the one before stays in the state for a moment,
            // and read again it skipped the next candidate untried (see failureOf).
            val failure = state.failureOf(request)
            when {
                failure != null -> if (candidate != null) {
                    if (!candidate.network) index += 1
                    else if (isMissingImage(failure)) {
                        failureCache.recordMissing(candidate.url)
                        networkReady = false
                    }
                }
                state is AsyncImagePainter.State.Success -> if (candidate?.network == true) {
                    failureCache.forget(candidate.url)
                }
                else -> Unit
            }
        }
        image
    }
}
