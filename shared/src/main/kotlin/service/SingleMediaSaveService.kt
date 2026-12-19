@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.FileNameTakenException
import com.valoser.futacha.shared.util. writeByteStreamReplacing
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.service.MediaSaveSource
import com.valoser.futacha.shared.service.withMediaSaveSource
import com.valoser.futacha.shared.service.isSupportedMediaSaveSource
import com.valoser.futacha.shared.util.hasEpochDurationExceeded
import com.valoser.futacha.shared.util.FUTABA_COMPAT_IMAGE_EXTENSIONS
import com.valoser.futacha.shared.util.FUTABA_COMPAT_VIDEO_EXTENSIONS
import com.valoser.futacha.shared.media.source.OriginalMediaSource
import com.valoser.futacha.shared.media.source.originalMediaSourceOrNull
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.MimeType
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import com.valoser.futacha.shared.media.localMediaSavePath
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.repository.buildThreadStorageLockKey

/** A destination failure aborts a batch instead of downloading every remaining item. */
class MediaSaveDestinationException(cause: Throwable) : IllegalStateException(
    "保存先に書き込めません。設定の「保存先」でフォルダを選び直してください。", cause
)

/** Single media (image/video) save service used from media preview dialogs. */
@OptIn(ExperimentalTime::class)
class SingleMediaSaveService(
    private val httpClient: FutachaHttp,
    private val fileSystem: FileSystem,
    private val originalMediaSource: OriginalMediaSource? = httpClient.originalMediaSourceOrNull()
) {

    suspend fun saveMedia(
        mediaUrl: String,
        boardId: String,
        threadId: String,
        baseSaveLocation: SaveLocation? = null,
        baseDirectory: String = MANUAL_SAVE_DIRECTORY,
        /** Null keeps structured thread storage; empty saves at the selected root. */
        storageDirectoryOverride: String? = null,
        useTypeSubdirectory: Boolean = true,
        outputFileNameOverride: String? = null,
        responseMediaFileName: ((String) -> String)? = null,
        /**
         * Locks only this file instead of the whole folder, so a bulk save can write several files of one
         * folder at once (R-1a). The caller must give every file its own name.
         */
        lockPerFile: Boolean = false,
        /**
         * Skips the download when a non-empty file of the fixed name [outputFileNameOverride] is already in the
         * folder (R-1b). Only with a fixed name and no type subfolder; the result then has alreadySaved = true.
         */
        skipIfAlreadySaved: Boolean = false,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Result<SavedMediaFile> = withContext(AppDispatchers.io) { com.valoser.futacha.shared.util.resultCatching {
        val normalizedUrl = mediaUrl.trim()
        if (!isSupportedMediaSaveSource(normalizedUrl)) {
            return@withContext Result.failure(IllegalArgumentException("このメディアURLは保存に対応していません"))
        }

        val storageId = storageDirectoryOverride?.sanitizeDirectoryCandidate()
            ?: buildThreadStorageId(boardId = boardId, threadId = threadId)
        val lockKey = buildThreadStorageLockKey(
            storageId = "media__${storageId.ifBlank { "manual_root" }}",
            baseDirectory = baseDirectory,
            baseSaveLocation = baseSaveLocation
        ).let { if (lockPerFile) "$it#$normalizedUrl" else it }

        val saveResult = ThreadStorageLockRegistry.withStorageLockOrNull(
            storageId = lockKey,
            waitTimeoutMillis = STORAGE_LOCK_WAIT_TIMEOUT_MILLIS
        ) {
                try {
                    Result.success(run {
                        requireWritableDestination(baseSaveLocation)
                        if (skipIfAlreadySaved && responseMediaFileName == null && !useTypeSubdirectory) {
                            alreadySavedFile(outputFileNameOverride, baseSaveLocation, baseDirectory, storageId)
                                ?.let { return@run it }
                        }
                        val startedAtMillis = Clock.System.now().toEpochMilliseconds()
                        withMediaSaveSource(httpClient, fileSystem, normalizedUrl, originalMediaSource) { source ->
                            val headerContentLength = source.declaredSize
                            if (headerContentLength > MAX_FILE_SIZE_BYTES) {
                                throw IllegalStateException(
                                    "保存に失敗しました: ファイルサイズが上限を超えています (${headerContentLength / 1024}KB)"
                                )
                            }

                            val contentType = source.contentType

                            val extension = if (responseMediaFileName != null) {
                                requireNotNull(resolveNewsSavedMediaExtension(normalizedUrl, contentType)) {
                                    "対応している画像・動画の形式ではありません"
                                }
                            } else (
                                getExtensionFromUrl(normalizedUrl)
                                    ?: getExtensionFromContentType(contentType)
                                    ?: DEFAULT_EXTENSION
                                ).lowercase()

                            val mediaType = resolveSavedMediaType(extension, contentType)
                            val targetSubDirectory = when (mediaType) {
                                SavedMediaType.VIDEO -> VIDEO_SUB_DIRECTORY
                                else -> IMAGE_SUB_DIRECTORY
                            }

                            val savedAt = Clock.System.now().toEpochMilliseconds()
                            val fileName = (responseMediaFileName?.invoke(extension) ?: outputFileNameOverride)
                                ?.substringAfterLast('/')
                                ?.substringAfterLast('\\')
                                ?.sanitizeFileNameCandidate()
                                ?.takeIf { it.isNotBlank() }
                                ?: buildOutputFileName(
                                    mediaUrl = normalizedUrl,
                                    extension = extension,
                                    savedAt = savedAt
                                )

                            val relativeMediaPath = if (useTypeSubdirectory) {
                                buildSingleMediaRelativePath(
                                    storageId = "",
                                    targetSubDirectory = targetSubDirectory,
                                    fileName = fileName
                                ).trimStart('/')
                            } else fileName
                            val storageTarget = buildThreadSaveStorageTarget(
                                saveLocation = baseSaveLocation,
                                baseDirectory = baseDirectory,
                                storageId = storageId
                            )
                            val relativePath = storageTarget.relativeStoragePath(relativeMediaPath)
                            val mediaBaseRelativePath = relativeMediaPath
                                .substringBeforeLast('/', missingDelimiterValue = "")

                            if (baseSaveLocation != null && mediaBaseRelativePath.isNotBlank()) {
                                fileSystem.createDirectory(
                                    baseSaveLocation,
                                    storageTarget.relativeStoragePath(mediaBaseRelativePath)
                                ).getOrThrow()
                            } else if (baseSaveLocation == null) {
                                fileSystem.createDirectory(
                                    storageTarget.absoluteStoragePath(mediaBaseRelativePath)
                                ).getOrThrow()
                            }
                            val sourcePath = com.valoser.futacha.shared.media.localMediaSavePath(normalizedUrl)
                            if (!normalizedUrl.startsWith("http", true)) {
                                val destination = fileSystem.resolveSavedFile(
                                    baseSaveLocation ?: SaveLocation.Path(baseDirectory), relativePath
                                ).getOrNull()
                                require(sourcePath != destination) { "元のファイルと保存先が同じです。別のフォルダを選んでください。" }
                            }
                            // A caller-chosen name is fixed per target, so a re-save lands on an
                            // existing file. Replace it only once the new bytes are complete: a
                            // failed or cancelled save must leave the previous file in place.
                            val replaceLocation = if (outputFileNameOverride != null || responseMediaFileName != null) {
                                baseSaveLocation ?: SaveLocation.Path(baseDirectory)
                            } else null
                            // A name made here from the time can be taken (another save of a file with the same name
                            // in the same millisecond, or a file someone put there): the next free one is used, a_1_2.jpg
                            // and on. A taken name writes nothing and reads nothing from the source (writeIntoNewFile),
                            // so the next try still has every byte. A name the caller chose is replaced as before.
                            var chosenPath = relativePath
                            var streamed: StreamedPayload? = null
                            for (attempt in 1..MAX_FREE_NAME_ATTEMPTS) {
                                val chosenMediaPath = if (attempt == 1) relativeMediaPath else withNameSuffix(relativeMediaPath, attempt)
                                chosenPath = storageTarget.relativeStoragePath(chosenMediaPath)
                                try {
                                    streamed = streamPayloadToStorage(
                                        source = source,
                                        binaryTarget = resolveThreadSaveBinaryWriteTarget(storageTarget, chosenMediaPath),
                                        replaceLocation = replaceLocation,
                                        replaceRelativePath = chosenPath,
                                        startedAtMillis = startedAtMillis,
                                        declaredSize = headerContentLength,
                                        onProgress = onProgress
                                    )
                                    break
                                } catch (taken: FileNameTakenException) {
                                    if (replaceLocation != null || attempt == MAX_FREE_NAME_ATTEMPTS) throw taken
                                }
                            }
                            val written = checkNotNull(streamed)
                            // The location may have kept the old file and written beside it.
                            val savedRelativePath = written.savedRelativePath ?: chosenPath

                            SavedMediaFile(
                                fileName = savedRelativePath.substringAfterLast('/'),
                                relativePath = savedRelativePath,
                                mediaType = mediaType,
                                byteSize = written.byteSize,
                                savedAtEpochMillis = savedAt
                            )
                        }
                    })
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
        }
        saveResult ?: Result.failure(
            IllegalStateException("保存処理が混雑しています。しばらく待ってから再試行してください。")
        )
    }}

    /** The file a bulk save already wrote under [fixedName], or null when it must be downloaded (R-1b). */
    private suspend fun alreadySavedFile(
        fixedName: String?,
        baseSaveLocation: SaveLocation?,
        baseDirectory: String,
        storageId: String
    ): SavedMediaFile? {
        val fileName = fixedName?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.sanitizeFileNameCandidate()?.takeIf { it.isNotBlank() } ?: return null
        val relativePath = buildThreadSaveStorageTarget(baseSaveLocation, baseDirectory, storageId)
            .relativeStoragePath(fileName)
        val size = try {
            fileSystem.getFileSize(baseSaveLocation ?: SaveLocation.Path(baseDirectory), relativePath)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            0L
        }
        if (size <= 0L) return null
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return SavedMediaFile(
            fileName = fileName,
            relativePath = relativePath,
            mediaType = resolveSavedMediaType(extension, null),
            byteSize = size,
            savedAtEpochMillis = Clock.System.now().toEpochMilliseconds(),
            alreadySaved = true
        )
    }

    private class StreamedPayload(val byteSize: Long, val savedRelativePath: String?)

    /** In particular, SAF checks its write grant here, before opening a network source. */
    private suspend fun requireWritableDestination(location: SaveLocation?) {
        if (location == null) return
        try {
            fileSystem.createDirectory(location, "").getOrThrow()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw MediaSaveDestinationException(failure)
        }
    }

    /**
     * Streams [source] to [binaryTarget]. With [replaceLocation] the bytes are written beside an
     * existing file and swapped in only when complete (see writeByteStreamReplacing); otherwise
     * the target is cleared first and written in place.
     */
    private suspend fun streamPayloadToStorage(
        source: MediaSaveSource,
        binaryTarget: ThreadSaveBinaryWriteTarget,
        replaceLocation: SaveLocation?,
        replaceRelativePath: String,
        startedAtMillis: Long,
        declaredSize: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): StreamedPayload {
        // Nothing is removed before the write: a new file is made only where the name is free (see writeNewInPlace).
        val buffer = ByteArray(STREAM_READ_BUFFER_BYTES)
        var totalBytesRead = 0L
        var zeroReadCount = 0
        var loopCount = 0L

        val copy: suspend (FileWriteSink) -> Unit = { sink ->
            while (true) {
                coroutineContext.ensureActive()
                val read = withTimeoutOrNull(READ_IDLE_TIMEOUT_MILLIS) {
                    source.read(buffer)
                } ?: throw IllegalStateException("保存に失敗しました: ストリーム読み込みがタイムアウトしました")

                if (read == -1) break
                if (read == 0) {
                    zeroReadCount += 1
                    if (zeroReadCount >= MAX_ZERO_READ_RETRIES) {
                        throw IllegalStateException("保存に失敗しました: メディアストリームが停止しました")
                    }
                    delay(ZERO_READ_BACKOFF_MILLIS)
                    continue
                }

                zeroReadCount = 0
                val requiredSize = totalBytesRead + read
                if (requiredSize > MAX_FILE_SIZE_BYTES) {
                    throw IllegalStateException("保存に失敗しました: 実際のファイルサイズが上限を超えました")
                }

                if (hasEpochDurationExceeded(
                        Clock.System.now().toEpochMilliseconds(),
                        startedAtMillis,
                        MAX_SAVE_DURATION_MILLIS
                    )
                ) {
                    throw IllegalStateException("保存に失敗しました: 処理時間が上限を超えました")
                }

                sink.write(buffer, 0, read)
                totalBytesRead = requiredSize
                onProgress(totalBytesRead, declaredSize)

                loopCount += 1
                if (loopCount % 32L == 0L) {
                    yield()
                }
            }
            // Checked inside the writer so a replacement is abandoned, not published, when the
            // payload turns out to be empty or short.
            if (totalBytesRead <= 0L) {
                throw IllegalStateException("保存に失敗しました: メディアファイルが空です")
            }
            check(declaredSize <= 0L || totalBytesRead == declaredSize) { "保存に失敗しました: ファイルを最後まで読み込めませんでした" }
        }

        // Nothing to remove by name after a failure: a failed in-place write removed the very file it made, and a
        // replacement never touched the existing file.
        var savedRelativePath: String? = null
        if (replaceLocation == null) {
            writeThreadSaveBinaryStream(
                fileSystem = fileSystem,
                target = binaryTarget,
                writeTimeoutMillis = WRITE_TIMEOUT_MILLIS,
                block = copy
            )
        } else {
            savedRelativePath = fileSystem.writeByteStreamReplacing(replaceLocation, replaceRelativePath) { output ->
                copy(object : FileWriteSink {
                    override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                        val completed = withTimeoutOrNull(WRITE_TIMEOUT_MILLIS) {
                            output.write(bytes, offset, length)
                            true
                        } ?: false
                        check(completed) { "Save aborted: timed out while writing media chunk" }
                    }
                })
            }.getOrThrow()
        }
        return StreamedPayload(totalBytesRead, savedRelativePath)
    }

    /** [path] with `_n` before its extension: `image/a_1.jpg` → `image/a_1_2.jpg`. */
    private fun withNameSuffix(path: String, n: Int): String {
        val folder = path.substringBeforeLast('/', missingDelimiterValue = "")
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val suffixed = if (dot <= 0) "${name}_$n" else "${name.substring(0, dot)}_$n${name.substring(dot)}"
        return if (folder.isEmpty()) suffixed else "$folder/$suffixed"
    }

    private fun buildOutputFileName(mediaUrl: String, extension: String, savedAt: Long): String {
        val fromUrl = mediaUrl
            .substringBefore('#')
            .substringBefore('?')
            .substringAfterLast('/')
            .takeIf { it.isNotBlank() }
            ?.sanitizeFileNameCandidate()

        val baseName = fromUrl
            ?.substringBeforeLast('.', missingDelimiterValue = fromUrl)
            ?.takeIf { it.isNotBlank() }
            ?: "media"

        val safeExtension = extension
            .trim()
            .lowercase()
            .ifBlank { DEFAULT_EXTENSION }

        return "${baseName}_${savedAt}.$safeExtension"
    }

    private fun String.sanitizeFileNameCandidate(): String {
        val sanitized = replace(INVALID_FILENAME_SEGMENT_REGEX, "_")
            .trim('_')
            .cutText(MAX_FILENAME_LENGTH)
        return sanitized.ifBlank { "media" }
    }

    private fun String.sanitizeDirectoryCandidate(): String =
        replace(INVALID_DIRECTORY_SEGMENT_REGEX, "_")
            .trim()
            .trim('.', '_')
            .cutText(MAX_FILENAME_LENGTH)

    private fun getExtensionFromUrl(url: String): String? {
        val sanitized = url
            .substringBefore('#')
            .substringBefore('?')
        val raw = sanitized.substringAfterLast('.', "")
        return raw.takeIf { candidate ->
            candidate.length in 2..6 && candidate.all { it.isLetterOrDigit() }
        }
    }

    private fun getExtensionFromContentType(contentType: MimeType?): String? {
        return when (contentType?.subtype?.lowercase()) {
            "jpeg", "jpg" -> "jpg"
            "png" -> "png"
            "gif" -> "gif"
            "webp" -> "webp"
            "mp4" -> "mp4"
            "webm" -> "webm"
            "quicktime", "mov" -> "mov"
            else -> null
        }
    }

    private fun resolveSavedMediaType(
        extension: String,
        contentType: MimeType?
    ): SavedMediaType {
        if (extension in VIDEO_EXTENSIONS) return SavedMediaType.VIDEO
        if (extension in IMAGE_EXTENSIONS) return SavedMediaType.IMAGE

        val type = contentType?.type?.lowercase().orEmpty()
        return when {
            type == "video" -> SavedMediaType.VIDEO
            type == "image" -> SavedMediaType.IMAGE
            else -> SavedMediaType.IMAGE
        }
    }

    companion object {
        private const val IMAGE_SUB_DIRECTORY = "images"
        private const val VIDEO_SUB_DIRECTORY = "videos"
        private const val DEFAULT_EXTENSION = "bin"
        /** Names tried for one save before its name counts as taken. */
        private const val MAX_FREE_NAME_ATTEMPTS = 20

        // Futaba uploads are usually smaller, but archived/external videos can
        // be much larger. Stream to disk under a finite per-file bound.
        private const val MAX_FILE_SIZE_BYTES = 512L * 1024L * 1024L
        private const val MAX_SAVE_DURATION_MILLIS = 15 * 60 * 1000L
        private const val STORAGE_LOCK_WAIT_TIMEOUT_MILLIS = 15_000L
        private const val READ_IDLE_TIMEOUT_MILLIS = 15_000L
        private const val WRITE_TIMEOUT_MILLIS = 15_000L
        private const val STREAM_READ_BUFFER_BYTES = 512 * 1024
        private const val MAX_ZERO_READ_RETRIES = 100
        private const val ZERO_READ_BACKOFF_MILLIS = 25L
        private const val MAX_FILENAME_LENGTH = 96

        private val INVALID_FILENAME_SEGMENT_REGEX = Regex("""[^A-Za-z0-9._()\-]""")
        private val INVALID_DIRECTORY_SEGMENT_REGEX = Regex("""[\\/:*?\"<>|\u0000-\u001F]""")
        private val IMAGE_EXTENSIONS = FUTABA_COMPAT_IMAGE_EXTENSIONS
        private val VIDEO_EXTENSIONS = FUTABA_COMPAT_VIDEO_EXTENSIONS
    }
}

data class SavedMediaFile(
    val fileName: String,
    val relativePath: String,
    val mediaType: SavedMediaType,
    val byteSize: Long,
    val savedAtEpochMillis: Long,
    /** True when a bulk save found this file already in the folder and did not download it again (R-1b). */
    val alreadySaved: Boolean = false
)

enum class SavedMediaType {
    IMAGE,
    VIDEO
}
