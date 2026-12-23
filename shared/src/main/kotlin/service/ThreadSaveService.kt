@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util.replaceFile
import com.valoser.futacha.shared.util.ReadLimitExceededException
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.FileType
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavePhase
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.localHistoryThumbnailPath
import com.valoser.futacha.shared.repository.requireSavedThreadMetadataWithinLimits
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.FUTABA_COMPAT_IMAGE_EXTENSIONS
import com.valoser.futacha.shared.util.FUTABA_COMPAT_VIDEO_EXTENSIONS
import com.valoser.futacha.shared.media.source.OriginalMediaSource
import com.valoser.futacha.shared.media.source.originalMediaSourceOrNull
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlin.random.Random
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.repository.evictableSavedMediaBytes
import com.valoser.futacha.shared.repository.buildThreadSaveGenerationStorageId

/**
 * 元HTML保存や外部リソース削除のオプション
 */
data class RawHtmlSaveOptions(
    val enable: Boolean = true,
    val stripExternalResources: Boolean = true
)

data class ThreadSaveLimits(
    val maxMediaItems: Int = ThreadSaveService.DEFAULT_MAX_MEDIA_ITEMS,
    val maxSaveDurationMs: Long = ThreadSaveService.DEFAULT_MAX_SAVE_DURATION_MS,
    val maxParallelDownloads: Int = ThreadSaveService.DEFAULT_MAX_PARALLEL_DOWNLOADS,
    val mediaDownloadStartDelayMs: Long = 0L,
    /**
     * False stores thumbnails only: originals and videos are not downloaded, but
     * those an earlier save (or its seed generation) already holds are kept.
     */
    val downloadFullMedia: Boolean = true,
    /**
     * False leaves out the originals of a post's 2nd and later files; their thumbnails and addresses stay. The first
     * file's are left out by the caller, which gives posts without its address.
     */
    val downloadExtraOriginals: Boolean = true,
    /** Stop media work early enough to publish a partial generation before the host deadline. */
    val mediaDownloadBudgetMs: Long? = null
)

data class ThreadSaveStorageOptions(
    val storageIdOverride: String? = null,
    val clearExistingOutput: Boolean = true,
    val reuseExistingMedia: Boolean = false,
    val pruneUnreferencedExistingMedia: Boolean = false,
    /**
     * An earlier generation of the same thread (same base directory) whose
     * media is linked into this output before downloading, so unchanged
     * originals and thumbnails are not fetched again. The caller must hold
     * that generation's storage lock. Only used for path-based folders.
     */
    val seedFromStorageId: String? = null
)

internal const val THREAD_SAVE_READ_IDLE_TIMEOUT_MILLIS = 30_000L

/** Nothing was written: another save or a deletion holds the thread's folder. */
internal const val THREAD_SAVE_FOLDER_IN_USE_MESSAGE =
    "このスレッドの保存フォルダは、別の保存か削除で使用中です。終わってからもう一度保存してください"

/** How long a save waits for a deletion (or another save) of the same folder before it says so. */
private const val FOLDER_LOCK_WAIT_MILLIS = 15_000L

/**
 * スレッド保存サービス
 */
@OptIn(ExperimentalTime::class)
class ThreadSaveService(
    private val httpClient: FutachaHttp,
    internal val fileSystem: FileSystem,
    private val originalMediaSource: OriginalMediaSource? = httpClient.originalMediaSourceOrNull()
) {
    private val _saveProgress = MutableStateFlow<SaveProgress?>(null)
    val saveProgress: StateFlow<SaveProgress?> = _saveProgress
    private val mediaWriteLocksGuard = Mutex()
    private val mediaWriteLocks = mutableMapOf<String, ThreadSaveMediaPathLock>()
    private val json = Json

    companion object {
        // Futaba videos regularly exceed the old 64 MiB guard. Downloads are
        // streamed to disk, so use a per-item ceiling that protects storage
        // without rejecting ordinary long MP4/WebM attachments.
        private const val MAX_FILE_SIZE_BYTES = 512L * 1024L * 1024L
        private const val MAX_THREAD_HTML_BYTES = 20L * 1024L * 1024L
        private const val MAX_EXISTING_METADATA_BYTES = 32L * 1024L * 1024L
        private const val MAX_TOTAL_SIZE_BYTES = 8L * 1024L * 1024L * 1024L
        // Large Futaba threads can contain thousands of images/videos. Keep
        // the internal budget aligned with the platform's 3-hour protection;
        // otherwise the service would still abort at the former 15-minute
        // ceiling even though the UI and foreground service remain alive.
        const val DEFAULT_MAX_SAVE_DURATION_MS = 3 * 60 * 60 * 1000L

        // サポートされる拡張子
        private val SUPPORTED_IMAGE_EXTENSIONS = FUTABA_COMPAT_IMAGE_EXTENSIONS
        private val SUPPORTED_VIDEO_EXTENSIONS = FUTABA_COMPAT_VIDEO_EXTENSIONS

        // FIX: 最大メディア数を制限
        const val DEFAULT_MAX_MEDIA_ITEMS = 3_000

        // リトライ設定
        private const val MAX_RETRIES = 3
        private const val RETRY_DELAY_MS = 1000L

        // Timeout for media body retrieval.
        private const val READ_IDLE_TIMEOUT_MILLIS = THREAD_SAVE_READ_IDLE_TIMEOUT_MILLIS
        private const val MEDIA_REQUEST_TIMEOUT_MILLIS = 30_000L
        private const val THREAD_HTML_FETCH_TIMEOUT_MILLIS = 30_000L
        private const val WRITE_TIMEOUT_MILLIS = 60_000L
        private const val STREAM_READ_BUFFER_BYTES = 512 * 1024
        private const val MAX_ZERO_READ_RETRIES = 100
        private const val ZERO_READ_BACKOFF_MILLIS = 25L
        const val DEFAULT_MAX_PARALLEL_DOWNLOADS = 2
    }

    /**
     * スレッドを保存
     * @param baseSaveLocation 保存先 (Path/TreeUri/Bookmark)。nullの場合は従来の文字列パスとしてMANUAL_SAVE_DIRECTORYを使用
     * @param baseDirectory 後方互換用の文字列パス (baseSaveLocationがnullの場合のみ使用)
     */
    @Suppress("UNUSED_PARAMETER")
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun saveThread(
        threadId: String,
        boardId: String,
        boardName: String,
        boardUrl: String,
        title: String,
        expiresAtLabel: String?,
        posts: List<Post>,
        /** Whether the page was cut short (no default: a caller that left it out recorded a part as the whole thread). */
        isTruncated: Boolean,
        truncationReason: String? = null,
        baseSaveLocation: SaveLocation? = null,
        baseDirectory: String = MANUAL_SAVE_DIRECTORY,
        writeMetadata: Boolean = baseDirectory == AUTO_SAVE_DIRECTORY,
        rawHtmlOptions: RawHtmlSaveOptions = RawHtmlSaveOptions(),
        limits: ThreadSaveLimits = ThreadSaveLimits(),
        storageOptions: ThreadSaveStorageOptions = ThreadSaveStorageOptions(),
        writeInitialMetadataBeforeMedia: Boolean = false,
        onInitialSavedThread: suspend (SavedThread) -> Unit = {},
        additionalMediaUrls: List<String> = emptyList(),
        /** Told the files of this save just before its record is written (the commit); see [ThreadSaveFiles]. */
        onFilesSaved: (ThreadSaveFiles) -> Unit = {},
        /**
         * What must follow the commit of a save into its own folder (the index, the message): run once the record is
         * written, where no cancel or timeout cuts it short (see the commit point below). Every production caller passes
         * it (ThreadSaveCommitArchitectureTest); a save into a staging folder that its caller commits passes nothing.
         */
        whenWritten: suspend (SavedThread) -> Unit = {}
    ): Result<SavedThread> = withContext(AppDispatchers.io + fileSystem.saveBatchContext()) { com.valoser.futacha.shared.util.resultCatching {
        val effectiveLimits = limits.copy(
            maxMediaItems = limits.maxMediaItems.coerceAtLeast(0),
            maxSaveDurationMs = limits.maxSaveDurationMs.coerceAtLeast(1L),
            maxParallelDownloads = limits.maxParallelDownloads.coerceAtLeast(1),
            mediaDownloadStartDelayMs = limits.mediaDownloadStartDelayMs.coerceAtLeast(0L)
        )
        val savedAtTimestamp = Clock.System.now().toEpochMilliseconds()
        val storageId = storageOptions.storageIdOverride
            ?.takeIf { it.isNotBlank() }
            ?: buildThreadSaveGenerationStorageId(
                boardId = boardId,
                threadId = threadId,
                savedAtEpochMillis = savedAtTimestamp,
                nonce = Random.nextInt(0, Int.MAX_VALUE).toString(36)
            )
        val storageTarget = buildThreadSaveStorageTarget(
            saveLocation = baseSaveLocation,
            baseDirectory = baseDirectory,
            storageId = storageId
        )
        // Every save holds its folder's lock from before the first file to after [whenWritten]: a deletion running at the
        // same time removed the folder of a thread saved again meanwhile, and the list went on naming it.
        com.valoser.futacha.shared.repository.ThreadStorageLockRegistry.withFolderOfASave(
            com.valoser.futacha.shared.repository.buildThreadStorageLockKey(storageId, baseDirectory, baseSaveLocation),
            FOLDER_LOCK_WAIT_MILLIS
        ) {
        var hasWrittenInitialMetadata = false
        try {
            Result.success(run {
                val startedAtMillis = savedAtTimestamp
                // 準備フェーズ
                updateProgress(SavePhase.PREPARING, 0, 1, "ディレクトリ作成中...")

                val boardPath = extractBoardPath(boardUrl, boardId)
                val opPostId = posts.firstOrNull()?.id

                prepareThreadSaveOutput(
                    fileSystem = fileSystem,
                    target = storageTarget,
                    request = ThreadSaveOutputPreparationRequest(
                        boardPath = boardPath,
                        clearExistingOutput = storageOptions.clearExistingOutput
                    )
                )

                // ダウンロードフェーズ
                var rawHtmlRelativePath: String? = null
                var threadGone = false
                val mediaPlan = buildThreadSaveMediaDownloadPlan(
                    posts = if (additionalMediaUrls.isEmpty()) posts else posts + additionalMediaUrls.distinct().mapIndexed { index, url ->
                        Post(id = "extra-$index", author = null, subject = null, timestamp = "",
                            messageHtml = "", imageUrl = url, thumbnailUrl = null)
                    },
                    maxMediaItems = effectiveLimits.maxMediaItems,
                    boardUrl = boardUrl,
                    downloadFullMedia = effectiveLimits.downloadFullMedia,
                    downloadExtraOriginals = effectiveLimits.downloadExtraOriginals,
                    retainOriginalsForReuse = storageOptions.reuseExistingMedia || storageOptions.seedFromStorageId != null
                )

                if (writeMetadata && writeInitialMetadataBeforeMedia) {
                    updateProgress(SavePhase.CONVERTING, 0, posts.size, "投稿変換中...")
                    val initialSavedPosts = buildThreadSaveSavedPosts(
                        posts = posts,
                        mediaKeyToFileInfoMap = emptyMap(),
                        urlToPathMap = emptyMap(),
                        updateProgress = { current, total ->
                            updateProgress(
                                SavePhase.CONVERTING,
                                current,
                                total,
                                "投稿変換中... ($current/$total)"
                            )
                        }
                    )
                    val initialMetadataSize = writeThreadSaveMetadataIfEnabled(
                        writeMetadata = true,
                        fileSystem = fileSystem,
                        target = storageTarget,
                        request = ThreadSaveMetadataWriteRequest(
                            threadId = threadId,
                            boardId = boardId,
                            boardName = boardName,
                            boardUrl = boardUrl,
                            title = title,
                            storageId = storageId,
                            savedAtTimestamp = savedAtTimestamp,
                            expiresAtLabel = expiresAtLabel,
                            savedPosts = initialSavedPosts,
                            rawHtmlRelativePath = null,
                            strippedExternalResources = rawHtmlOptions.stripExternalResources,
                            isTruncated = isTruncated,
                            truncationReason = truncationReason,
                            baseTotalSize = 0L,
                            // Nothing fetched yet: a save cut short here is counted from its posts by the rebuild.
                            mediaOutcome = null,
                            contentFingerprint = null
                        ),
                        encodeMetadata = json::encodeToString
                    )
                    hasWrittenInitialMetadata = true
                    onInitialSavedThread(
                        buildThreadSaveSavedThread(
                            threadId = threadId,
                            boardId = boardId,
                            boardName = boardName,
                            title = title,
                            storageId = storageId,
                            thumbnailPath = null,
                            savedAtTimestamp = savedAtTimestamp,
                            postCount = posts.size,
                            imageCount = 0,
                            videoCount = 0,
                            totalSize = initialMetadataSize,
                            downloadFailureCount = 0,
                            skippedMediaCount = 0,
                            totalMediaCount = mediaPlan.totalMediaCount,
                            isContentTruncated = isTruncated,
                            statusOverride = SaveStatus.DOWNLOADING
                        )
                    )
                }

                val existingMetadata = if (storageOptions.reuseExistingMedia) {
                    loadThreadSaveExistingMetadata(storageTarget)
                } else {
                    null
                }
                val previousMetadata = existingMetadata?.metadata
                // Overwriting saves keep files from a failed earlier run; the sidecar
                // lists the ones that finished downloading before that run ended.
                val keepsPartialMedia = storageOptions.reuseExistingMedia && !storageOptions.clearExistingOutput
                val partialMedia = if (keepsPartialMedia) readThreadSavePartialMedia(storageTarget) else emptyMap()
                val seedSourceId = storageOptions.seedFromStorageId
                    ?.takeIf { it.isNotBlank() && it != storageId && baseSaveLocation == null }
                // The generation the index names, which this save replaces: all it holds is taken over, or nothing is
                // replaced (a record that cannot be read just now stops the save, as the folder's own does).
                val seedSource = seedSourceId?.let { buildThreadSaveStorageTarget(saveLocation = null, baseDirectory = baseDirectory, storageId = it) }
                val seedPosts = seedSource?.let { loadThreadSaveExistingMetadata(it) }?.metadata?.posts.orEmpty()
                val earlierPosts = previousMetadata?.posts.orEmpty() + seedPosts
                if (seedSource != null && seedPosts.isNotEmpty()) {
                    linkMediaFromGeneration(seedSource, storageTarget, seedPosts, boardPath, mediaPlan.scheduledItems, opPostId)
                }
                val reusableMediaSeed = if (earlierPosts.isNotEmpty() || partialMedia.isNotEmpty()) {
                    buildReusableThreadSaveMediaSeed(
                        target = storageTarget,
                        earlierPosts = earlierPosts,
                        partialMedia = partialMedia,
                        boardPath = boardPath,
                        scheduledItems = mediaPlan.scheduledItems,
                        opPostId = opPostId
                    )
                } else {
                    ThreadSaveMediaDownloadSeed()
                }
                val remainingMediaPlan = if (
                    reusableMediaSeed.mediaKeyToFileInfoMap.isEmpty() && effectiveLimits.downloadFullMedia
                ) {
                    mediaPlan
                } else {
                    mediaPlan.copy(
                        scheduledItems = mediaPlan.scheduledItems.filterNot { mediaItem ->
                            (!effectiveLimits.downloadFullMedia &&
                                mediaItem.requestType == ThreadSaveMediaRequestType.FULL_IMAGE) ||
                                buildThreadSaveMediaDownloadKey(
                                    mediaItem.url,
                                    mediaItem.requestType
                                ) in reusableMediaSeed.mediaKeyToFileInfoMap
                        }
                    )
                }

                if (
                    effectiveLimits.mediaDownloadStartDelayMs > 0L &&
                    remainingMediaPlan.scheduledItems.isNotEmpty()
                ) {
                    delay(effectiveLimits.mediaDownloadStartDelayMs)
                }

                // FIX: メディア数が異常に多い場合は警告
                if (mediaPlan.totalMediaCount > effectiveLimits.maxMediaItems) {
                    Logger.w(
                        "ThreadSaveService",
                        "Thread has ${mediaPlan.totalMediaCount} media items (max: ${effectiveLimits.maxMediaItems}), some may be skipped"
                    )
                }

                val mediaDownloadResult = executeThreadSaveMediaDownloadPlan(
                    plan = remainingMediaPlan,
                    opPostId = opPostId,
                    chunkSize = 50,
                    maxParallelDownloads = effectiveLimits.maxParallelDownloads,
                    maxRetries = MAX_RETRIES,
                    retryDelayMillis = RETRY_DELAY_MS,
                    logTag = "ThreadSaveService",
                    createUrlToPathMap = { createThreadSaveLruCache(effectiveLimits.maxMediaItems) },
                    createMediaKeyToFileInfoMap = { createThreadSaveLruCache(effectiveLimits.maxMediaItems) },
                    initialSeed = reusableMediaSeed,
                    shouldContinueDownloading = {
                        effectiveLimits.mediaDownloadBudgetMs?.let {
                            Clock.System.now().toEpochMilliseconds() - startedAtMillis < it
                        } ?: true
                    },
                    updateProgress = { current, total ->
                        updateProgress(
                            SavePhase.DOWNLOADING,
                            current,
                            total,
                            "メディアダウンロード中... ($current/$total)"
                        )
                    },
                    downloadMedia = { mediaItem ->
                        suspend fun download() = downloadAndSaveMedia(
                            url = mediaItem.url,
                            storageTarget = storageTarget,
                            boardPath = boardPath,
                            requestType = mediaItem.requestType,
                            postId = mediaItem.postId,
                            startedAtMillis = startedAtMillis,
                            maxSaveDurationMs = effectiveLimits.maxSaveDurationMs,
                            useResponseMediaType = com.valoser.futacha.shared.site.isAimogeNewsBoard(boardUrl)
                        )
                        val budget = effectiveLimits.mediaDownloadBudgetMs
                        if (budget == null) download() else {
                            val remaining = budget - (Clock.System.now().toEpochMilliseconds() - startedAtMillis)
                            kotlinx.coroutines.withTimeoutOrNull(remaining.coerceAtLeast(1L)) { download() }
                                ?: Result.failure(okio.IOException("Auto-save media budget reached"))
                        }
                    },
                    enforceBudget = { totalSizeBytes ->
                        enforceBudget(totalSizeBytes, startedAtMillis, effectiveLimits.maxSaveDurationMs)
                    },
                    onChunkApplied = { stored ->
                        if (keepsPartialMedia) writeThreadSavePartialMedia(storageTarget, stored)
                    }
                )
                val urlToPathMap = mediaDownloadResult.urlToPathMap
                val mediaKeyToFileInfoMap = mediaDownloadResult.mediaKeyToFileInfoMap
                val mediaCounts = mediaDownloadResult.mediaCounts
                var totalSize = mediaDownloadResult.totalSizeBytes
                val downloadFailureCount = mediaDownloadResult.downloadFailureCount
                val skippedMediaCount = mediaDownloadResult.skippedMediaCount
                val totalMediaCount = mediaPlan.totalMediaCount

                if (rawHtmlOptions.enable) {
                    updateProgress(SavePhase.CONVERTING, 0, 1, "HTMLを保存中...")
                }
                val rawHtmlWriteResult = saveThreadRawHtmlIfEnabled(
                    enabled = rawHtmlOptions.enable,
                    fileSystem = fileSystem,
                    target = storageTarget,
                    threadId = threadId,
                    fetchOriginalHtml = { fetchThreadHtml(boardUrl, threadId) },
                    rewriteHtml = { originalHtml ->
                        withContext(AppDispatchers.parsing) {
                            rewriteOriginalHtml(
                                html = originalHtml,
                                boardPath = boardPath,
                                urlToPathMap = urlToPathMap,
                                stripExternalResources = rawHtmlOptions.stripExternalResources
                            )
                        }
                    },
                    logWarning = { message ->
                        Logger.w("ThreadSaveService", message)
                    }
                )
                rawHtmlRelativePath = rawHtmlWriteResult.relativePath
                threadGone = rawHtmlWriteResult.threadGone
                totalSize += rawHtmlWriteResult.sizeBytes

                // 変換フェーズ
                updateProgress(SavePhase.CONVERTING, 0, posts.size, "HTML変換中...")
                val pagePosts = buildThreadSaveSavedPosts(
                    posts = posts,
                    mediaKeyToFileInfoMap = mediaKeyToFileInfoMap,
                    urlToPathMap = urlToPathMap,
                    updateProgress = { current, total ->
                        updateProgress(
                            SavePhase.CONVERTING,
                            current,
                            total,
                            "投稿変換中... ($current/$total)"
                        )
                    }
                )

                // What the earlier save holds and this one did not fetch stays named by the record that replaces it.
                val carriedSave = carryEarlierSave(pagePosts, earlierPosts, keepPostsNotOnThePage = isTruncated) { path ->
                    earlierThreadSaveFile(path, storageTarget, seedSource)
                }
                val savedPosts = carriedSave.posts
                val carriedFiles = carriedSave.carriedFiles
                val carriedBytes = carriedFiles.sumOf { it.byteSize }
                val carriedHtml = previousMetadata?.rawHtmlPath?.takeIf {
                    rawHtmlRelativePath == null && isReusableThreadSaveRelativePath(it) &&
                        earlierThreadSaveFile(it, storageTarget, null) is EarlierFile.Held
                }
                val imageCount = mediaCounts.imageCount + carriedFiles.count { it.fileType == FileType.FULL_IMAGE }
                val videoCount = mediaCounts.videoCount + carriedFiles.count { it.fileType == FileType.VIDEO }

                // 完了フェーズ
                updateProgress(SavePhase.FINALIZING, 0, 1, "完了処理中...")

                updateProgress(SavePhase.FINALIZING, 1, 1, "完了")

                // メタデータを書き出す（オフライン復元とインデックス用） - 自動保存のみ
                if (existingMetadata != null && !storageOptions.clearExistingOutput) {
                    writeThreadSaveMetadataBackup(
                        target = storageTarget,
                        payload = existingMetadata.payload
                    )
                }
                val metadataPayload = buildThreadSaveMetadataPayloadIfEnabled(
                    writeMetadata = writeMetadata,
                    request = ThreadSaveMetadataWriteRequest(
                        threadId = threadId,
                        boardId = boardId,
                        boardName = boardName,
                        boardUrl = boardUrl,
                        title = title,
                        storageId = storageId,
                        savedAtTimestamp = savedAtTimestamp,
                        expiresAtLabel = expiresAtLabel,
                        savedPosts = savedPosts,
                        rawHtmlRelativePath = rawHtmlRelativePath ?: carriedHtml,
                        strippedExternalResources = rawHtmlOptions.stripExternalResources,
                        isTruncated = isTruncated,
                        truncationReason = truncationReason,
                        baseTotalSize = totalSize + carriedBytes,
                        isHtmlMissing = rawHtmlOptions.enable && rawHtmlRelativePath == null && !threadGone,
                        mediaOutcome = com.valoser.futacha.shared.model.SavedMediaOutcome(
                            imageCount = imageCount,
                            videoCount = videoCount,
                            downloadFailureCount = downloadFailureCount,
                            skippedMediaCount = skippedMediaCount,
                            totalMediaCount = totalMediaCount,
                            goneFailureCount = mediaDownloadResult.goneFailureCount
                        ),
                        contentFingerprint = threadContentFingerprint(posts)
                    ),
                    encodeMetadata = json::encodeToString
                )
                val writtenSize = totalSize + (metadataPayload?.size ?: 0L)
                val finalTotalSize = writtenSize + carriedBytes
                // Checked before the commit point: a save over its budget fails with the earlier record in place.
                enforceBudget(writtenSize, startedAtMillis, effectiveLimits.maxSaveDurationMs)
                val savedThread = buildThreadSaveSavedThread(
                    threadId = threadId,
                    boardId = boardId,
                    boardName = boardName,
                    title = title,
                    storageId = storageId,
                    thumbnailPath = mediaCounts.thumbnailPath ?: savedPosts.firstOrNull()?.localHistoryThumbnailPath(boardUrl),
                    savedAtTimestamp = savedAtTimestamp,
                    postCount = savedPosts.size,
                    imageCount = imageCount,
                    videoCount = videoCount,
                    totalSize = finalTotalSize,
                    downloadFailureCount = downloadFailureCount,
                    skippedMediaCount = skippedMediaCount,
                    totalMediaCount = totalMediaCount,
                    // As the record written says it: its bodies may have been cut to fit, which the request does not know.
                    isContentTruncated = metadataPayload?.isTruncated ?: isTruncated,
                    isHtmlMissing = rawHtmlOptions.enable && rawHtmlRelativePath == null && !threadGone,
                    goneFailureCount = mediaDownloadResult.goneFailureCount,
                    mediaSize = evictableSavedMediaBytes((mediaKeyToFileInfoMap.values + carriedFiles).map { it.relativePath to it.byteSize })
                        .coerceAtMost(finalTotalSize)
                )
                // The commit point, and everything after it, as one step no cancel or timeout cuts short: the record is
                // written, the files it no longer names are removed, and [whenWritten] runs. A cancel that came during it
                // still ends the save, after it; the caller then says what [whenWritten] found (saved), not "cancelled"
                // (that told the person a save failed whose record was already replaced, and left it out of the index).
                // A cancel that came before the commit point stops the save here, with the earlier record in place.
                coroutineContext.ensureActive()
                val savedHtml = rawHtmlRelativePath
                onFilesSaved(ThreadSaveFiles(urlToPathMap.values.toSet(), when {
                    !rawHtmlOptions.enable -> ThreadSaveHtmlOutcome.NotAsked
                    savedHtml != null -> ThreadSaveHtmlOutcome.Saved(savedHtml)
                    threadGone -> ThreadSaveHtmlOutcome.ThreadGone(carriedHtml)
                    else -> ThreadSaveHtmlOutcome.Failed(carriedHtml)
                }))
                withContext(NonCancellable) {
                    metadataPayload?.let { writeThreadSaveMetadataPayload(fileSystem, storageTarget, it.payload) }
                    // Written whole under the folder's lock: the resume of an interrupted purge keeps it, though the
                    // index learns of it later (an auto-save's, only after the lock is let go).
                    com.valoser.futacha.shared.repository.FoldersWrittenSincePurge.note(
                        com.valoser.futacha.shared.repository.buildThreadStorageLockKey(storageId, baseDirectory, baseSaveLocation)
                    )
                    // The clean-up after the commit cannot fail the save: what it leaves is found by the next save.
                    runSuspendCatchingPreservingCancellation {
                        if (keepsPartialMedia && writeMetadata) deleteThreadSavePartialMedia(storageTarget)
                        if (storageOptions.pruneUnreferencedExistingMedia && previousMetadata != null) {
                            pruneUnreferencedThreadSaveMedia(
                                target = storageTarget,
                                previousMetadata = previousMetadata,
                                currentFiles = mediaKeyToFileInfoMap,
                                namedPaths = savedPosts.flatMapTo(HashSet()) { it.savedFilePaths() }
                            )
                        }
                    }.onFailure { Logger.w("ThreadSaveService", "Cleaning up after the save of $storageId: ${it.message}") }
                    runSuspendCatchingPreservingCancellation { whenWritten(savedThread) }
                        .onFailure { Logger.w("ThreadSaveService", "After the save of $storageId was written: ${it.message}") }
                }
                savedThread
            })
        } catch (e: CancellationException) {
            if (!hasWrittenInitialMetadata && storageOptions.clearExistingOutput) {
                withContext(NonCancellable) {
                    runSuspendCatchingPreservingCancellation {
                        cleanupThreadSaveFailedOutput(
                            fileSystem = fileSystem,
                            target = storageTarget
                        )
                    }.onFailure { cleanupError ->
                        Logger.w(
                            "ThreadSaveService",
                            "Failed to cleanup canceled save for $storageId: ${cleanupError.message}"
                        )
                    }
                }
            }
            throw e
        } catch (t: Throwable) {
            if (!hasWrittenInitialMetadata && storageOptions.clearExistingOutput) {
                runSuspendCatchingPreservingCancellation {
                    cleanupThreadSaveFailedOutput(
                        fileSystem = fileSystem,
                        target = storageTarget
                    )
                }.onFailure { cleanupError ->
                    Logger.w("ThreadSaveService", "Failed to cleanup failed save for $storageId: ${cleanupError.message}")
                }
            }
            Result.failure(t)
        }
        } ?: Result.failure(IllegalStateException(THREAD_SAVE_FOLDER_IN_USE_MESSAGE))
    }}

    private data class ExistingThreadSaveMedia(
        val relativePath: String,
        val fileType: FileType,
        /** Size recorded by the partial-media sidecar; the file must still match it. */
        val expectedBytes: Long? = null
    )

    private data class ExistingThreadSaveMetadata(
        val metadata: SavedThreadMetadata,
        val payload: String
    )

    /**
     * The earlier save's record (or its backup). None when there is no earlier record, or it is broken for good (it
     * cannot be decoded, or is too large). When the record is there but could not be read just now, the save stops:
     * it would write its own record over it with no backup, and the earlier save's pictures would no longer be known
     * (that used to happen). A later save reads it again.
     */
    private suspend fun loadThreadSaveExistingMetadata(
        target: ThreadSaveStorageTarget
    ): ExistingThreadSaveMetadata? {
        val main = readThreadSaveMetadataPayload(target, "metadata.json")
        if (main is ThreadSaveMetadataRead.Found) return main.value
        val backup = readThreadSaveMetadataPayload(target, "metadata.json.backup")
        if (backup is ThreadSaveMetadataRead.Found) return backup.value
        if (main is ThreadSaveMetadataRead.Unreadable) {
            throw EarlierSaveKeptException("前の保存の情報を読み込めなかったため、保存しませんでした", main.cause)
        }
        return null
    }

    private sealed interface ThreadSaveMetadataRead {
        class Found(val value: ExistingThreadSaveMetadata) : ThreadSaveMetadataRead
        /** Not there, or broken for good. */
        data object None : ThreadSaveMetadataRead
        /** There, but the read failed (it may pass later). */
        class Unreadable(val cause: Throwable) : ThreadSaveMetadataRead
    }

    private suspend fun readThreadSaveMetadataPayload(
        target: ThreadSaveStorageTarget,
        relativePath: String
    ): ThreadSaveMetadataRead {
        val payload = runSuspendCatchingPreservingCancellation { readThreadSaveText(target, relativePath) }
            .getOrElse { error ->
                if (error is IllegalArgumentException) return ThreadSaveMetadataRead.None // too large: broken for good
                // A lookup that fails keeps it as unreadable, never "not there".
                val there = if (target.saveLocation != null) {
                    fileSystem.presence(target.saveLocation, target.relativeStoragePath(relativePath))
                } else {
                    fileSystem.presence(target.absoluteStoragePath(relativePath))
                } != FilePresence.Missing
                return if (there) ThreadSaveMetadataRead.Unreadable(error) else ThreadSaveMetadataRead.None
            }
        return runSuspendCatchingPreservingCancellation {
            withContext(AppDispatchers.parsing) {
                ExistingThreadSaveMetadata(
                    metadata = requireSavedThreadMetadataWithinLimits(
                        json.decodeStored<SavedThreadMetadata>(payload)
                    ),
                    payload = payload
                )
            }
        }.fold({ ThreadSaveMetadataRead.Found(it) }, { ThreadSaveMetadataRead.None })
    }

    private suspend fun readThreadSaveText(
        target: ThreadSaveStorageTarget,
        relativePath: String
    ): String {
        val payload = if (target.saveLocation != null) {
            // Written by writeByteStreamReplacing: a save cut short may have left it under its dated name.
            fileSystem.readStringWithin(target.saveLocation, target.relativeStoragePath(relativePath), MAX_EXISTING_METADATA_BYTES)
        } else {
            fileSystem.readStringWithin(target.absoluteStoragePath(relativePath), MAX_EXISTING_METADATA_BYTES)
        }.getOrElse { failure ->
            if (failure is ReadLimitExceededException) throw IllegalArgumentException("Existing thread metadata is too large", failure)
            throw failure
        }
        return payload
    }

    /**
     * Links the media the plan asks for from another generation ([source]) into [target], where they are not there yet.
     * One that could not be linked is fetched, and if that fails too, [earlierThreadSaveFile] tries the link once more.
     */
    private suspend fun linkMediaFromGeneration(
        source: ThreadSaveStorageTarget,
        target: ThreadSaveStorageTarget,
        sourcePosts: List<SavedPost>,
        boardPath: String,
        scheduledItems: List<ThreadSaveScheduledMediaItem>,
        opPostId: String?
    ) {
        val sourceSeed = buildReusableThreadSaveMediaSeed(source, sourcePosts, emptyMap(), boardPath, scheduledItems, opPostId)
        sourceSeed.mediaKeyToFileInfoMap.values.map { it.relativePath }.distinct().forEach { relativePath ->
            if (measureExistingThreadSaveMedia(target, relativePath) != null) return@forEach
            fileSystem.linkOrCopy(source.absoluteStoragePath(relativePath), target.absoluteStoragePath(relativePath))
                .onFailure { Logger.w("ThreadSaveService", "Could not take over $relativePath: ${it.message}") }
        }
    }

    /**
     * A file an earlier save names, for the record that replaces it: held in [target], or taken over from [seedSource],
     * the generation the index will drop. Fails when it is there (or may be) and cannot be taken over: the save then
     * fails with the earlier one in place, instead of taking its pictures with it.
     */
    private suspend fun earlierThreadSaveFile(
        relativePath: String,
        target: ThreadSaveStorageTarget,
        seedSource: ThreadSaveStorageTarget?
    ): EarlierFile {
        if (!isReusableThreadSaveRelativePath(relativePath)) return EarlierFile.Gone
        measureExistingThreadSaveMedia(target, relativePath)?.let { return EarlierFile.Held(it) }
        val own = if (target.saveLocation != null) fileSystem.presence(target.saveLocation, target.relativeStoragePath(relativePath))
        else fileSystem.presence(target.absoluteStoragePath(relativePath))
        if (seedSource == null) return if (own == FilePresence.Missing) EarlierFile.Gone else EarlierFile.Held(0L)
        val from = seedSource.absoluteStoragePath(relativePath)
        if (fileSystem.presence(from) == FilePresence.Missing) {
            return if (own == FilePresence.Missing) EarlierFile.Gone else EarlierFile.Held(0L)
        }
        fileSystem.linkOrCopy(from, target.absoluteStoragePath(relativePath)).getOrElse { failure ->
            throw EarlierSaveKeptException("前の保存の画像を引き継げなかったため、保存しませんでした", failure)
        }
        return EarlierFile.Held(measureExistingThreadSaveMedia(target, relativePath) ?: 0L)
    }

    private suspend fun readThreadSavePartialMedia(target: ThreadSaveStorageTarget): Map<String, ThreadSavePartialMediaEntry> =
        runSuspendCatchingPreservingCancellation {
            val payload = readThreadSaveText(target, THREAD_SAVE_PARTIAL_MEDIA_FILE)
            json.decodeFromString<Map<String, ThreadSavePartialMediaEntry>>(payload)
        }.getOrElse { emptyMap() } // Missing or damaged: download as usual.

    private suspend fun writeThreadSavePartialMedia(
        target: ThreadSaveStorageTarget,
        stored: Map<String, ThreadSaveLocalFileInfo>
    ) {
        val payload = json.encodeToString(
            stored.mapValues { (_, info) -> ThreadSavePartialMediaEntry(info.relativePath, info.fileType.name, info.byteSize) }
        )
        runSuspendCatchingPreservingCancellation {
            if (target.saveLocation != null) {
                fileSystem.replaceFile(target.saveLocation, target.relativeStoragePath(THREAD_SAVE_PARTIAL_MEDIA_FILE), payload).getOrThrow()
            } else {
                fileSystem.writeString(target.absoluteStoragePath(THREAD_SAVE_PARTIAL_MEDIA_FILE), payload).getOrThrow()
            }
        }.onFailure { Logger.w("ThreadSaveService", "Failed to record downloaded media: ${it.message}") }
    }

    private suspend fun deleteThreadSavePartialMedia(target: ThreadSaveStorageTarget) {
        if (target.saveLocation != null) {
            fileSystem.delete(target.saveLocation, target.relativeStoragePath(THREAD_SAVE_PARTIAL_MEDIA_FILE))
        } else {
            fileSystem.delete(target.absoluteStoragePath(THREAD_SAVE_PARTIAL_MEDIA_FILE))
        }
    }

    private fun isSafeThreadSavePartialPath(relativePath: String, boardPath: String): Boolean {
        val boardPrefix = boardPath.trim('/').takeIf { it.isNotEmpty() }?.let { "$it/" } ?: ""
        return relativePath.startsWith(boardPrefix) && relativePath.split('/').none { it == ".." || it.isEmpty() }
    }

    private suspend fun writeThreadSaveMetadataBackup(
        target: ThreadSaveStorageTarget,
        payload: String
    ) {
        runSuspendCatchingPreservingCancellation {
            if (target.saveLocation != null) {
                fileSystem.replaceFile(
                    target.saveLocation,
                    target.relativeStoragePath("metadata.json.backup"),
                    payload
                ).getOrThrow()
            } else {
                fileSystem.writeString(
                    target.absoluteStoragePath("metadata.json.backup"),
                    payload
                ).getOrThrow()
            }
        }.onFailure { error ->
            Logger.w(
                "ThreadSaveService",
                "Failed to write auto-save metadata backup: ${error.message}"
            )
        }
    }

    private suspend fun buildReusableThreadSaveMediaSeed(
        target: ThreadSaveStorageTarget,
        earlierPosts: List<SavedPost>,
        partialMedia: Map<String, ThreadSavePartialMediaEntry>,
        boardPath: String,
        scheduledItems: List<ThreadSaveScheduledMediaItem>,
        opPostId: String?
    ): ThreadSaveMediaDownloadSeed {
        val existingMediaByKey = buildExistingThreadSaveMediaMap(earlierPosts).toMutableMap()
        // Sidecar entries only fill gaps, and only when they stay inside this
        // thread's folder with a known file type.
        partialMedia.forEach { (mediaKey, entry) ->
            if (mediaKey in existingMediaByKey) return@forEach
            val fileType = FileType.entries.firstOrNull { it.name == entry.fileType } ?: return@forEach
            if (!isSafeThreadSavePartialPath(entry.relativePath, boardPath)) return@forEach
            existingMediaByKey[mediaKey] = ExistingThreadSaveMedia(entry.relativePath, fileType, entry.byteSize)
        }
        if (existingMediaByKey.isEmpty()) return ThreadSaveMediaDownloadSeed()
        val existingMediaByPath = existingMediaByKey.values.associateBy { it.relativePath }

        val urlToPathMap = linkedMapOf<String, String>()
        val mediaKeyToFileInfoMap = linkedMapOf<String, ThreadSaveLocalFileInfo>()
        val countedRelativePaths = linkedSetOf<String>()
        var mediaCounts = ThreadSaveMediaCounts()
        var totalSizeBytes = 0L

        scheduledItems.forEach { mediaItem ->
            val mediaKey = buildThreadSaveMediaDownloadKey(mediaItem.url, mediaItem.requestType)
            val existingMedia = existingMediaByKey[mediaKey]
                ?: resolveExpectedExistingThreadSaveMedia(
                    boardPath = boardPath,
                    mediaItem = mediaItem,
                    existingMediaByPath = existingMediaByPath
                )
                ?: return@forEach
            val sizeBytes = measureExistingThreadSaveMedia(target, existingMedia.relativePath) ?: return@forEach
            if (existingMedia.expectedBytes != null && sizeBytes != existingMedia.expectedBytes) return@forEach
            val fileInfo = ThreadSaveLocalFileInfo(
                relativePath = existingMedia.relativePath,
                fileType = existingMedia.fileType,
                byteSize = sizeBytes
            )
            mediaKeyToFileInfoMap[mediaKey] = fileInfo
            when (mediaItem.requestType) {
                ThreadSaveMediaRequestType.THUMBNAIL -> {
                    if (urlToPathMap[mediaItem.url] == null) {
                        urlToPathMap[mediaItem.url] = existingMedia.relativePath
                    }
                }
                ThreadSaveMediaRequestType.FULL_IMAGE -> {
                    urlToPathMap[mediaItem.url] = existingMedia.relativePath
                }
            }
            mediaCounts = updateThreadSaveMediaCounts(
                current = mediaCounts,
                fileType = existingMedia.fileType,
                relativePath = existingMedia.relativePath,
                postId = mediaItem.postId,
                opPostId = opPostId
            )
            if (countedRelativePaths.add(existingMedia.relativePath)) {
                totalSizeBytes += sizeBytes
            }
        }

        return ThreadSaveMediaDownloadSeed(
            urlToPathMap = urlToPathMap,
            mediaKeyToFileInfoMap = mediaKeyToFileInfoMap,
            mediaCounts = mediaCounts,
            totalSizeBytes = totalSizeBytes
        )
    }

    private fun buildExistingThreadSaveMediaMap(
        posts: List<SavedPost>
    ): Map<String, ExistingThreadSaveMedia> {
        val result = linkedMapOf<String, ExistingThreadSaveMedia>()
        posts.forEach { post ->
            addExistingThreadSaveMedia(
                result = result,
                url = post.originalThumbnailUrl,
                requestType = ThreadSaveMediaRequestType.THUMBNAIL,
                relativePath = post.localThumbnailPath,
                fileType = FileType.THUMBNAIL
            )
            addExistingThreadSaveMedia(
                result = result,
                url = post.originalImageUrl,
                requestType = ThreadSaveMediaRequestType.FULL_IMAGE,
                relativePath = post.localImagePath,
                fileType = FileType.FULL_IMAGE
            )
            addExistingThreadSaveMedia(
                result = result,
                url = post.originalVideoUrl,
                requestType = ThreadSaveMediaRequestType.FULL_IMAGE,
                relativePath = post.localVideoPath,
                fileType = FileType.VIDEO
            )
            post.extraAttachments.forEach { extra ->
                addExistingThreadSaveMedia(result, extra.originalThumbnailUrl, ThreadSaveMediaRequestType.THUMBNAIL,
                    extra.localThumbnailPath, FileType.THUMBNAIL)
                addExistingThreadSaveMedia(result, extra.originalUrl, ThreadSaveMediaRequestType.FULL_IMAGE,
                    extra.localPath, com.valoser.futacha.shared.util.savedFullFileKind(extra.originalUrl))
            }
        }
        return result
    }

    private fun resolveExpectedExistingThreadSaveMedia(
        boardPath: String,
        mediaItem: ThreadSaveScheduledMediaItem,
        existingMediaByPath: Map<String, ExistingThreadSaveMedia>
    ): ExistingThreadSaveMedia? {
        val extension = getThreadSaveExtensionFromUrl(mediaItem.url)
            ?.lowercase()
            ?.takeIf(::isThreadSaveSupportedExtension)
            ?: return null
        val fileType = resolveThreadSaveFileType(mediaItem.requestType, extension)
        val fileName = resolveThreadSaveFileName(
            url = mediaItem.url,
            extension = extension,
            postId = mediaItem.postId,
            timestampMillis = 0L
        )
        val relativePath = buildThreadSaveRelativePath(boardPath, fileType, fileName)
        return existingMediaByPath[relativePath]?.takeIf { it.fileType == fileType }
    }

    private fun addExistingThreadSaveMedia(
        result: MutableMap<String, ExistingThreadSaveMedia>,
        url: String?,
        requestType: ThreadSaveMediaRequestType,
        relativePath: String?,
        fileType: FileType
    ) {
        val normalizedUrl = url?.takeIf { it.isNotBlank() } ?: return
        val normalizedPath = relativePath
            ?.trim()
            ?.takeIf(::isReusableThreadSaveRelativePath)
            ?: return
        val mediaKey = buildThreadSaveMediaDownloadKey(normalizedUrl, requestType)
        if (mediaKey !in result) {
            result[mediaKey] = ExistingThreadSaveMedia(
                relativePath = normalizedPath,
                fileType = fileType
            )
        }
    }

    private fun isReusableThreadSaveRelativePath(path: String): Boolean {
        return path.isNotBlank() &&
            !path.startsWith("/") &&
            !path.startsWith("content://") &&
            !path.startsWith("file://") &&
            !path.contains("../") &&
            !path.contains("/..")
    }

    private suspend fun measureExistingThreadSaveMedia(
        target: ThreadSaveStorageTarget,
        relativePath: String
    ): Long? {
        // A size is a hint for reusing the earlier file: a lookup that fails reads as nothing to reuse, and the media
        // is fetched again, as when the file is missing.
        val size = if (target.saveLocation != null) {
            fileSystem.getFileSizeOrUnknown(target.saveLocation, target.relativeStoragePath(relativePath))
        } else {
            fileSystem.getFileSizeOrUnknown(target.absoluteStoragePath(relativePath))
        }
        return size.takeIf { it > 0L }
    }

    /**
     * Removes only the earlier files that this save replaced: an earlier file of a picture this save holds in another
     * file now. Every other earlier file stays: a picture this save did not ask for (an "HTML only" or "thumbnails only"
     * save after a full one), one it could not fetch again (a failed lookup made it try, and the thread was gone), or
     * one of a post that is gone. They used to be removed, and the pictures of an earlier save were lost. Deleting the
     * saved thread still removes its whole folder.
     */
    private suspend fun pruneUnreferencedThreadSaveMedia(
        target: ThreadSaveStorageTarget,
        previousMetadata: SavedThreadMetadata,
        currentFiles: Map<String, ThreadSaveLocalFileInfo>,
        /** What the new record names, also from the earlier save. */
        namedPaths: Set<String>
    ) {
        val currentPaths = currentFiles.values.mapTo(HashSet(namedPaths)) { it.relativePath }
        buildExistingThreadSaveMediaMap(previousMetadata.posts)
            .mapNotNull { (key, earlier) ->
                val now = currentFiles[key]?.relativePath ?: return@mapNotNull null
                earlier.relativePath.takeIf { it != now && it !in currentPaths && isReusableThreadSaveRelativePath(it) }
            }
            .distinct()
            .forEach { relativePath ->
                runSuspendCatchingPreservingCancellation {
                    if (target.saveLocation != null) {
                        fileSystem.delete(target.saveLocation, target.relativeStoragePath(relativePath)).getOrThrow()
                    } else {
                        fileSystem.delete(target.absoluteStoragePath(relativePath)).getOrThrow()
                    }
                }.onFailure { error ->
                    Logger.w(
                        "ThreadSaveService",
                        "Failed to prune unreferenced auto-save media $relativePath: ${error.message}"
                    )
                }
            }
    }

    /**
     * メディアをダウンロードして即座にファイルに保存（メモリ効率的）
     * @param saveLocation 保存先 (Path/TreeUri/Bookmark)。nullの場合は従来の文字列パス使用
     */
    private suspend fun downloadAndSaveMedia(
        url: String,
        storageTarget: ThreadSaveStorageTarget,
        boardPath: String,
        requestType: ThreadSaveMediaRequestType,
        postId: String,
        startedAtMillis: Long,
        maxSaveDurationMs: Long,
        useResponseMediaType: Boolean
    ): Result<ThreadSaveLocalFileInfo> {
        return downloadAndStoreThreadSaveMedia(
            httpClient = httpClient,
            fileSystem = fileSystem,
            logTag = "ThreadSaveService",
            originalMediaSource = originalMediaSource,
            request = ThreadSaveMediaDownloadRequest(
                url = url,
                target = storageTarget,
                boardPath = boardPath,
                requestType = requestType,
                postId = postId,
                startedAtMillis = startedAtMillis,
                mediaRequestTimeoutMillis = MEDIA_REQUEST_TIMEOUT_MILLIS,
                maxFileSizeBytes = MAX_FILE_SIZE_BYTES,
                maxSaveDurationMs = maxSaveDurationMs,
                streamReadBufferBytes = STREAM_READ_BUFFER_BYTES,
                maxZeroReadRetries = MAX_ZERO_READ_RETRIES,
                zeroReadBackoffMillis = ZERO_READ_BACKOFF_MILLIS,
                readIdleTimeoutMillis = READ_IDLE_TIMEOUT_MILLIS,
                writeTimeoutMillis = WRITE_TIMEOUT_MILLIS,
                nowMillis = { Clock.System.now().toEpochMilliseconds() },
                useResponseMediaType = useResponseMediaType,
                withMediaWriteLock = { relativePath, block ->
                    withMediaWriteLock(relativePath, block)
                }
            )
        )
    }

    /**
     * 元HTMLをローカルファイル向けに調整
     */
    private fun rewriteOriginalHtml(
        html: String,
        boardPath: String,
        urlToPathMap: Map<String, String>,
        stripExternalResources: Boolean
    ): String {
        return rewriteSavedOriginalHtml(html, boardPath, urlToPathMap, stripExternalResources)
    }

    /**
     * 板URLから板パス部分を抽出（例: https://may.2chan.net/b -> b）
     */
    private fun extractBoardPath(boardUrl: String, boardIdFallback: String): String {
        return extractThreadSaveBoardPath(boardUrl, boardIdFallback)
    }

    /**
     * スレッドHTMLを取得（Shift_JISを維持したまま文字列化）
     */
    private suspend fun fetchThreadHtml(boardUrl: String, threadId: String): Result<String> {
        return fetchThreadSaveHtml(
            httpClient = httpClient,
            request = ThreadSaveHtmlFetchRequest(
                boardUrl = boardUrl,
                threadId = threadId,
                threadHtmlFetchTimeoutMillis = THREAD_HTML_FETCH_TIMEOUT_MILLIS,
                maxThreadHtmlBytes = MAX_THREAD_HTML_BYTES,
                streamReadBufferBytes = STREAM_READ_BUFFER_BYTES,
                maxZeroReadRetries = MAX_ZERO_READ_RETRIES,
                zeroReadBackoffMillis = ZERO_READ_BACKOFF_MILLIS,
                readIdleTimeoutMillis = READ_IDLE_TIMEOUT_MILLIS
            )
        )
    }

    /**
     * URLから拡張子を取得
     */
    /**
     * 進捗を更新
     */
    private fun updateProgress(phase: SavePhase, current: Int, total: Int, currentItem: String) {
        _saveProgress.value = SaveProgress(phase, current, total, currentItem)
    }

    /** Clears a completed run before a new progress dialog is presented. */
    fun resetSaveProgress() {
        _saveProgress.value = null
    }

    private suspend fun <T> withMediaWriteLock(relativePath: String, block: suspend () -> T): T {
        return withThreadSaveMediaWriteLock(
            relativePath = relativePath,
            mediaWriteLocksGuard = mediaWriteLocksGuard,
            mediaWriteLocks = mediaWriteLocks,
            block = block
        )
    }

    /**
     * 保存処理の総容量/時間を監視し、上限を超えたら例外で中断する
     */
    private fun enforceBudget(totalSizeBytes: Long, startedAtMillis: Long, maxSaveDurationMs: Long) {
        enforceThreadSaveBudget(
            totalSizeBytes = totalSizeBytes,
            startedAtMillis = startedAtMillis,
            nowMillis = Clock.System.now().toEpochMilliseconds(),
            maxTotalSizeBytes = MAX_TOTAL_SIZE_BYTES,
            maxSaveDurationMs = maxSaveDurationMs
        )
    }
}
