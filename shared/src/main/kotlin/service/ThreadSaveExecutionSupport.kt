package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.repository.ThreadSaveMetadataPayload
import com.valoser.futacha.shared.repository.fitThreadSaveMetadataPayload
import com.valoser.futacha.shared.util.mapSuspendCatching
import com.valoser.futacha.shared.site.isAimogeNewsBoard
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.FileType
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext

/** Written while an overwriting save downloads media; removed once its metadata is saved. */
internal const val THREAD_SAVE_PARTIAL_MEDIA_FILE = "media-reuse.partial.json"

@kotlinx.serialization.Serializable
internal data class ThreadSavePartialMediaEntry(
    val relativePath: String,
    val fileType: String,
    val byteSize: Long
)

internal data class ThreadSaveLocalFileInfo(
    val relativePath: String,
    val fileType: FileType,
    val byteSize: Long
)

internal data class ThreadSaveScheduledMediaItem(
    val url: String,
    val requestType: ThreadSaveMediaRequestType,
    val postId: String
)

internal data class ThreadSaveMediaDownloadPlan(
    val scheduledItems: List<ThreadSaveScheduledMediaItem>,
    val totalMediaCount: Int,
    val skippedMediaCount: Int = (totalMediaCount - scheduledItems.size).coerceAtLeast(0)
)

internal data class ThreadSaveMediaDownloadBatchResult(
    val urlToPathMap: Map<String, String>,
    val mediaKeyToFileInfoMap: Map<String, ThreadSaveLocalFileInfo>,
    val mediaCounts: ThreadSaveMediaCounts,
    val totalSizeBytes: Long,
    val downloadFailureCount: Int,
    val skippedMediaCount: Int,
    val goneFailureCount: Int = 0
)

internal data class ThreadSaveMediaDownloadSeed(
    val urlToPathMap: Map<String, String> = emptyMap(),
    val mediaKeyToFileInfoMap: Map<String, ThreadSaveLocalFileInfo> = emptyMap(),
    val mediaCounts: ThreadSaveMediaCounts = ThreadSaveMediaCounts(),
    val totalSizeBytes: Long = 0L
)

internal data class ThreadSaveMetadataWriteRequest(
    val threadId: String,
    val boardId: String,
    val boardName: String,
    val boardUrl: String,
    val title: String,
    val storageId: String,
    val savedAtTimestamp: Long,
    val expiresAtLabel: String?,
    val savedPosts: List<SavedPost>,
    val rawHtmlRelativePath: String?,
    val strippedExternalResources: Boolean,
    val isTruncated: Boolean,
    val truncationReason: String?,
    val baseTotalSize: Long,
    val isHtmlMissing: Boolean = false,
    /** Null only for the first write of a save still under way (no file fetched yet). */
    val mediaOutcome: com.valoser.futacha.shared.model.SavedMediaOutcome?,
    /** Of the posts saved; null only for the first write of a save still under way. */
    val contentFingerprint: String?
)

internal data class ThreadSaveRawHtmlWriteResult(
    val relativePath: String?,
    val sizeBytes: Long,
    /** The thread page answered 404/410: it has fallen, so there is no original HTML to keep (may 1448774997). */
    val threadGone: Boolean = false
)

/** The thread page is gone from the server (404/410). */
internal class ThreadSaveThreadGoneException(status: String) : Exception("Thread is gone: $status")

internal data class ThreadSaveOutputPreparationRequest(
    val boardPath: String,
    val clearExistingOutput: Boolean = true
)

internal data class ThreadSaveMediaPathLock(
    val mutex: Mutex,
    var holders: Int = 0
)

internal fun buildThreadSaveMediaDownloadPlan(
    posts: List<Post>,
    maxMediaItems: Int,
    boardUrl: String = "",
    downloadFullMedia: Boolean = true,
    retainOriginalsForReuse: Boolean = false,
    downloadExtraOriginals: Boolean = true
): ThreadSaveMediaDownloadPlan {
    val isNews = isAimogeNewsBoard(boardUrl)
    val scheduledKeys = linkedSetOf<String>()
    val scheduledItems = buildList {
        posts.forEach { post ->
            val extras = threadSaveExtraAttachments(post)
            val sharedNewsImage = isNews && post.imageUrl != null && post.imageUrl == post.thumbnailUrl
            val thumbnail = post.thumbnailUrl.takeUnless { sharedNewsImage && downloadFullMedia }
            val keepOriginal = downloadFullMedia || (retainOriginalsForReuse && !sharedNewsImage)
            val original = post.imageUrl.takeIf { keepOriginal }
            (listOf(thumbnail to original) + extras.map { it.thumbnailUrl to it.url.takeIf { downloadExtraOriginals && (downloadFullMedia || retainOriginalsForReuse) } }).forEach { (thumbnailUrl, imageUrl) ->
            thumbnailUrl?.let { thumbnailUrl ->
                val key = buildThreadSaveMediaDownloadKey(thumbnailUrl, ThreadSaveMediaRequestType.THUMBNAIL)
                if (scheduledKeys.add(key) && size < maxMediaItems) {
                    add(
                        ThreadSaveScheduledMediaItem(
                            url = thumbnailUrl,
                            requestType = ThreadSaveMediaRequestType.THUMBNAIL,
                            postId = post.id
                        )
                    )
                }
            }
            imageUrl?.let { imageUrl ->
                val key = buildThreadSaveMediaDownloadKey(imageUrl, ThreadSaveMediaRequestType.FULL_IMAGE)
                if (scheduledKeys.add(key) && size < maxMediaItems) {
                    add(
                        ThreadSaveScheduledMediaItem(
                            url = imageUrl,
                            requestType = ThreadSaveMediaRequestType.FULL_IMAGE,
                            postId = post.id
                        )
                    )
                }
            }
            }
        }
    }
    return ThreadSaveMediaDownloadPlan(
        scheduledItems = scheduledItems,
        totalMediaCount = scheduledKeys.size
    )
}

internal suspend fun executeThreadSaveMediaDownloadPlan(
    plan: ThreadSaveMediaDownloadPlan,
    opPostId: String?,
    chunkSize: Int,
    maxParallelDownloads: Int,
    maxRetries: Int,
    retryDelayMillis: Long,
    logTag: String,
    createUrlToPathMap: () -> MutableMap<String, String>,
    createMediaKeyToFileInfoMap: () -> MutableMap<String, ThreadSaveLocalFileInfo>,
    initialSeed: ThreadSaveMediaDownloadSeed = ThreadSaveMediaDownloadSeed(),
    updateProgress: (current: Int, total: Int) -> Unit,
    downloadMedia: suspend (ThreadSaveScheduledMediaItem) -> Result<ThreadSaveLocalFileInfo>,
    enforceBudget: (Long) -> Unit,
    /** Called after every chunk with all media stored so far (seeded and downloaded). */
    onChunkApplied: suspend (Map<String, ThreadSaveLocalFileInfo>) -> Unit = {},
    shouldContinueDownloading: () -> Boolean = { true }
): ThreadSaveMediaDownloadBatchResult {
    val accumulator = ThreadSaveMediaDownloadAccumulator(
        urlToPathMap = createUrlToPathMap().also { it.putAll(initialSeed.urlToPathMap) },
        mediaKeyToFileInfoMap = createMediaKeyToFileInfoMap().also {
            it.putAll(initialSeed.mediaKeyToFileInfoMap)
        },
        mediaCounts = initialSeed.mediaCounts,
        totalSizeBytes = initialSeed.totalSizeBytes
    )
    val progressTotal = minOf(plan.totalMediaCount, plan.scheduledItems.size)
    var processedMediaCount = 0
    val execution = ThreadSaveMediaDownloadExecutionContext(
        maxRetries = maxRetries,
        retryDelayMillis = retryDelayMillis,
        progressTotal = progressTotal,
        logTag = logTag,
        updateProgress = updateProgress,
        checkBudget = {
            enforceBudget(accumulator.totalSizeBytes)
        },
        downloadMedia = downloadMedia,
        shouldContinueDownloading = shouldContinueDownloading
    )

    // Phase 14 11-D5: files of the running batch that are already stored. A cancelled save (the notification's
    // キャンセル, the service's time limit) records them with the applied ones, so the next save of the thread
    // continues from them instead of fetching the whole thread again (measured: it fetched everything again).
    val storedInBatch = java.util.concurrent.ConcurrentHashMap<String, ThreadSaveLocalFileInfo>()
    try {
        chunks@ for (itemChunk in plan.scheduledItems.chunked(chunkSize)) {
            coroutineContext.ensureActive()
            yield()
            enforceBudget(accumulator.totalSizeBytes)

            for (itemBatch in itemChunk.chunked(maxParallelDownloads)) {
                coroutineContext.ensureActive()
                if (!shouldContinueDownloading()) break@chunks
                val nextProgressIndex = processedMediaCount + 1
                val results = executeThreadSaveMediaBatch(
                    itemBatch = itemBatch,
                    firstProgressIndex = nextProgressIndex,
                    execution = execution,
                    onStored = { item, fileInfo ->
                        storedInBatch[buildThreadSaveMediaDownloadKey(item.url, item.requestType)] = fileInfo
                    }
                )
                processedMediaCount += itemBatch.size
                applyThreadSaveMediaBatchResults(
                    results = results,
                    accumulator = accumulator,
                    opPostId = opPostId,
                    enforceBudget = enforceBudget,
                    logTag = logTag
                )
                storedInBatch.clear()
            }
            onChunkApplied(accumulator.mediaKeyToFileInfoMap.toMap())
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        val stored = accumulator.mediaKeyToFileInfoMap.toMap() + storedInBatch
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            runCatching { onChunkApplied(stored) }
        }
        throw cancelled
    }

    return ThreadSaveMediaDownloadBatchResult(
        urlToPathMap = accumulator.urlToPathMap,
        mediaKeyToFileInfoMap = accumulator.mediaKeyToFileInfoMap,
        mediaCounts = accumulator.mediaCounts,
        totalSizeBytes = accumulator.totalSizeBytes,
        downloadFailureCount = accumulator.downloadFailureCount,
        goneFailureCount = accumulator.goneFailureCount,
        skippedMediaCount = plan.skippedMediaCount + plan.scheduledItems.size - processedMediaCount
    )
}

internal suspend fun buildThreadSaveSavedPosts(
    posts: List<Post>,
    mediaKeyToFileInfoMap: Map<String, ThreadSaveLocalFileInfo>,
    urlToPathMap: Map<String, String>,
    updateProgress: (current: Int, total: Int) -> Unit
): List<SavedPost> {
    val savedPosts = ArrayList<SavedPost>(posts.size)
    posts.forEachIndexed { index, post ->
        coroutineContext.ensureActive()
        if (index % 32 == 0) {
            yield()
        }
        updateProgress(index + 1, posts.size)
        savedPosts += buildThreadSaveSavedPost(
            post = post,
            resolvedMedia = resolveThreadSavePostMedia(
                post = post,
                mediaKeyToFileInfoMap = mediaKeyToFileInfoMap
            ),
            urlToPathMap = urlToPathMap,
            mediaKeyToFileInfoMap = mediaKeyToFileInfoMap
        )
    }
    return savedPosts
}

internal suspend fun prepareThreadSaveOutput(
    fileSystem: FileSystem,
    target: ThreadSaveStorageTarget,
    request: ThreadSaveOutputPreparationRequest
) {
    prepareThreadSaveStorageTarget(
        fileSystem = fileSystem,
        target = target,
        boardPath = request.boardPath,
        clearExistingOutput = request.clearExistingOutput
    )
}

/**
 * The record a save writes, and its size, or null when the save writes none. Built before the record is written, so
 * the save checks its budget with the record's size before its commit point (a budget failure after the write told the
 * person the save failed with its record already replaced).
 */
internal fun buildThreadSaveMetadataPayloadIfEnabled(
    writeMetadata: Boolean,
    request: ThreadSaveMetadataWriteRequest,
    encodeMetadata: (SavedThreadMetadata) -> String
): ThreadSaveMetadataPayload? {
    if (!writeMetadata) {
        return null
    }
    val metadata = SavedThreadMetadata(
        threadId = request.threadId,
        boardId = request.boardId,
        boardName = request.boardName,
        boardUrl = request.boardUrl,
        title = request.title,
        storageId = request.storageId,
        savedAt = request.savedAtTimestamp,
        expiresAtLabel = request.expiresAtLabel,
        posts = request.savedPosts,
        totalSize = 0L,
        rawHtmlPath = request.rawHtmlRelativePath,
        strippedExternalResources = request.strippedExternalResources,
        isTruncated = request.isTruncated,
        truncationReason = request.truncationReason,
        isHtmlMissing = request.isHtmlMissing,
        version = 1,
        mediaOutcome = request.mediaOutcome,
        contentFingerprint = request.contentFingerprint
    )
    return fitThreadSaveMetadataPayload(
        metadata = metadata,
        baseTotalSize = request.baseTotalSize,
        encodeMetadata = encodeMetadata
    )
}

/** Builds and writes the record in one step (the first record of a save, before its pictures); its size, 0 for none. */
internal suspend fun writeThreadSaveMetadataIfEnabled(
    writeMetadata: Boolean,
    fileSystem: FileSystem,
    target: ThreadSaveStorageTarget,
    request: ThreadSaveMetadataWriteRequest,
    encodeMetadata: (SavedThreadMetadata) -> String
): Long {
    val (payload, size) = buildThreadSaveMetadataPayloadIfEnabled(writeMetadata, request, encodeMetadata) ?: return 0L
    writeThreadSaveMetadataPayload(fileSystem, target, payload)
    return size
}

/** Writes the record [buildThreadSaveMetadataPayloadIfEnabled] built: the commit point of a save into its own folder. */
internal suspend fun writeThreadSaveMetadataPayload(
    fileSystem: FileSystem,
    target: ThreadSaveStorageTarget,
    payload: String
) {
    val _ = writeThreadSaveTextFile(
        fileSystem = fileSystem,
        target = target,
        relativePath = "metadata.json",
        content = payload
    )
}

internal suspend fun saveThreadRawHtmlIfEnabled(
    enabled: Boolean,
    fileSystem: FileSystem,
    target: ThreadSaveStorageTarget,
    threadId: String,
    fetchOriginalHtml: suspend () -> Result<String>,
    rewriteHtml: suspend (String) -> String,
    logWarning: (String) -> Unit
): ThreadSaveRawHtmlWriteResult {
    if (!enabled) {
        return ThreadSaveRawHtmlWriteResult(relativePath = null, sizeBytes = 0L)
    }

    return fetchOriginalHtml()
        .mapSuspendCatching { originalHtml ->
            coroutineContext.ensureActive()
            val rewritten = rewriteHtml(originalHtml)
            coroutineContext.ensureActive()
            val fileName = "$threadId.htm"
            val sizeBytes = writeThreadSaveTextFile(
                fileSystem = fileSystem,
                target = target,
                relativePath = fileName,
                content = rewritten
            )
            ThreadSaveRawHtmlWriteResult(relativePath = fileName, sizeBytes = sizeBytes)
        }
        .getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            logWarning("Failed to save raw HTML: ${error.message}")
            ThreadSaveRawHtmlWriteResult(relativePath = null, sizeBytes = 0L, threadGone = error is ThreadSaveThreadGoneException)
        }
}

internal fun buildThreadSaveSavedThread(
    threadId: String,
    boardId: String,
    boardName: String,
    title: String,
    storageId: String,
    thumbnailPath: String?,
    savedAtTimestamp: Long,
    postCount: Int,
    imageCount: Int,
    videoCount: Int,
    totalSize: Long,
    downloadFailureCount: Int,
    skippedMediaCount: Int,
    totalMediaCount: Int,
    isContentTruncated: Boolean = false,
    statusOverride: SaveStatus? = null,
    isHtmlMissing: Boolean = false,
    goneFailureCount: Int = 0,
    mediaSize: Long? = null
): SavedThread {
    return SavedThread(
        threadId = threadId,
        boardId = boardId,
        boardName = boardName,
        title = title,
        storageId = storageId,
        thumbnailPath = thumbnailPath,
        savedAt = savedAtTimestamp,
        postCount = postCount,
        imageCount = imageCount,
        videoCount = videoCount,
        totalSize = totalSize,
        mediaSize = mediaSize,
        incompleteMediaCount = downloadFailureCount + skippedMediaCount,
        isHtmlMissing = isHtmlMissing,
        status = statusOverride ?: threadSaveStatusOf(
            com.valoser.futacha.shared.model.SavedMediaOutcome(
                imageCount, videoCount, downloadFailureCount, skippedMediaCount, totalMediaCount, goneFailureCount
            ),
            isContentTruncated = isContentTruncated,
            isHtmlMissing = isHtmlMissing
        )
    )
}

internal fun threadSaveStatusOf(
    outcome: com.valoser.futacha.shared.model.SavedMediaOutcome,
    isContentTruncated: Boolean,
    isHtmlMissing: Boolean
): SaveStatus = outcome.status(isContentTruncated = isContentTruncated, isHtmlMissing = isHtmlMissing)

internal suspend fun <T> withThreadSaveMediaWriteLock(
    relativePath: String,
    mediaWriteLocksGuard: Mutex,
    mediaWriteLocks: MutableMap<String, ThreadSaveMediaPathLock>,
    block: suspend () -> T
): T {
    val lockEntry = mediaWriteLocksGuard.withLock {
        val entry = mediaWriteLocks.getOrPut(relativePath) { ThreadSaveMediaPathLock(Mutex()) }
        entry.holders += 1
        entry
    }
    return try {
        lockEntry.mutex.withLock {
            block()
        }
    } finally {
        withContext(NonCancellable) {
            mediaWriteLocksGuard.withLock {
                val current = mediaWriteLocks[relativePath]
                if (current === lockEntry) {
                    current.holders -= 1
                    if (current.holders <= 0 && !current.mutex.isLocked) {
                        mediaWriteLocks.remove(relativePath)
                    }
                }
            }
        }
    }
}

internal suspend fun cleanupThreadSaveFailedOutput(
    fileSystem: FileSystem,
    target: ThreadSaveStorageTarget
) {
    cleanupThreadSaveStorageTarget(fileSystem, target)
}
