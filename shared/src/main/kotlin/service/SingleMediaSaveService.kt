@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.SilenceLimit
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.FileNameTakenException
import com.valoser.futacha.shared.util.ContentDigest
import com.valoser.futacha.shared.util.ProvenContent
import com.valoser.futacha.shared.util.ProvenContent.Companion.proveContent
import com.valoser.futacha.shared.util.counted
import com.valoser.futacha.shared.util.writeNewFile
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.service.MediaSaveSource
import com.valoser.futacha.shared.service.withMediaSaveSource
import com.valoser.futacha.shared.service.isSupportedMediaSaveSource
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
         * Skips the download when an earlier save into this folder wrote this very address there and the file still
         * holds what it wrote ([SavedMediaRecords]); the result then has alreadySaved = true. A file of the same name
         * alone proves nothing: it is downloaded, and compared.
         */
        skipIfAlreadySaved: Boolean = false,
        /**
         * Runs once a file this save wrote took its name, before anything that can be cancelled: a cancel after that
         * point still ends the call with a cancellation (the way back to the caller's thread checks for it), so a caller
         * that counts the saved files counts here, not on the answer. Not run for a file already there
         * ([SavedMediaFile.alreadySaved]). No default: each caller decides what a saved file means to it.
         */
        whenWritten: (SavedMediaFile) -> Unit,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Result<SavedMediaFile> = withContext(AppDispatchers.io) { com.valoser.futacha.shared.util.resultCatching {
        val normalizedUrl = mediaUrl.trim()
        if (!isSupportedMediaSaveSource(normalizedUrl)) {
            return@withContext Result.failure(IllegalArgumentException("このメディアURLは保存に対応していません"))
        }

        val storageId = storageDirectoryOverride?.sanitizeDirectoryCandidate()
            ?: buildThreadStorageId(boardId = boardId, threadId = threadId)
        val folderKey = buildThreadStorageLockKey(
            storageId = "media__${storageId.ifBlank { "manual_root" }}",
            baseDirectory = baseDirectory,
            baseSaveLocation = baseSaveLocation
        )
        val lockKey = if (lockPerFile) "$folderKey#$normalizedUrl" else folderKey
        val location = baseSaveLocation ?: SaveLocation.Path(baseDirectory)
        // A folder holds one thread's pictures; the destination's root holds those of all, so there it is told apart.
        val recordsPlace = if (storageId.isBlank()) "$folderKey#$boardId/$threadId" else folderKey
        val records = if (skipIfAlreadySaved) SavedMediaRecords(fileSystem, recordsPlace) else null

        val saveResult = ThreadStorageLockRegistry.withStorageLockOrNull(
            storageId = lockKey,
            waitTimeoutMillis = STORAGE_LOCK_WAIT_TIMEOUT_MILLIS
        ) {
                try {
                    Result.success(run {
                        requireWritableDestination(baseSaveLocation)
                        records?.provenCopy(location, normalizedUrl)?.let { return@run alreadySaved(it) }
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
                            // A caller-chosen name is fixed per target, so a save can land on a file that is
                            // there: that file is never replaced (nothing says whose it is or what it holds). The
                            // same content counts as saved already; other content goes beside it, name_2.jpg and on.
                            if (outputFileNameOverride != null || responseMediaFileName != null) {
                                return@withMediaSaveSource saveBesideEarlierFiles(
                                    location = location,
                                    relativePath = relativePath,
                                    normalizedUrl = normalizedUrl,
                                    records = records,
                                    mediaType = mediaType,
                                    savedAt = savedAt,
                                    whenWritten = whenWritten,
                                    copyInto = payloadCopy(source, headerContentLength, onProgress)
                                )
                            }
                            // A name made here from the time can be taken (another save of a file with the same name
                            // in the same millisecond, or a file someone put there): the next free one is used, a_1_2.jpg
                            // and on. A taken name writes nothing and reads nothing from the source (writeIntoNewFile),
                            // so the next try still has every byte.
                            var chosenPath = relativePath
                            var byteSize = -1L
                            var written: ContentDigest? = null
                            val copyInto = payloadCopy(source, headerContentLength, onProgress)
                            for (attempt in 1..MAX_FREE_NAME_ATTEMPTS) {
                                val chosenMediaPath = if (attempt == 1) relativeMediaPath else withNameSuffix(relativeMediaPath, attempt)
                                chosenPath = storageTarget.relativeStoragePath(chosenMediaPath)
                                try {
                                    val _ = writeThreadSaveBinaryStream(
                                        fileSystem = fileSystem,
                                        target = resolveThreadSaveBinaryWriteTarget(storageTarget, chosenMediaPath),
                                        writeTimeoutMillis = WRITE_TIMEOUT_MILLIS,
                                    ) { sink ->
                                        val count = ContentDigest.ContentCount()
                                        byteSize = copyInto(sink.counted(count))
                                        written = count.end()
                                    }
                                    break
                                } catch (taken: FileNameTakenException) {
                                    if (attempt == MAX_FREE_NAME_ATTEMPTS) throw taken
                                }
                            }
                            // The commit: told before the first point a cancel can end the call at.
                            SavedMediaFile(
                                fileName = chosenPath.substringAfterLast('/'),
                                relativePath = chosenPath,
                                mediaType = mediaType,
                                byteSize = byteSize,
                                savedAtEpochMillis = savedAt
                            ).also(whenWritten).also { written?.let { digest -> records?.remember(normalizedUrl, chosenPath, digest) } }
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

    /**
     * Writes the payload under [relativePath], or beside a file that is there (`name_2.jpg` and on), never over one.
     * A file under one of those names that holds exactly what was downloaded is this picture, saved before: nothing is
     * published then. Compared by content while the download waits under its hidden name (see [writeNewFile]).
     */
    private suspend fun saveBesideEarlierFiles(
        location: SaveLocation,
        relativePath: String,
        normalizedUrl: String,
        records: SavedMediaRecords?,
        mediaType: SavedMediaType,
        savedAt: Long,
        whenWritten: (SavedMediaFile) -> Unit,
        copyInto: suspend (FileWriteSink) -> Long,
    ): SavedMediaFile {
        val folder = relativePath.substringBeforeLast('/', missingDelimiterValue = "")
        val candidates = (1..MAX_FREE_NAME_ATTEMPTS).map { if (it == 1) relativePath else withNameSuffix(relativePath, it) }
        val fileName = relativePath.substringAfterLast('/')
        val dot = fileName.lastIndexOf('.').takeIf { it > 0 } ?: fileName.length
        var digest: ContentDigest? = null
        var sameThere: ProvenContent? = null
        val savedAs = try {
            fileSystem.writeNewFile(
                location, folder, ownStem = fileName.substring(0, dot), extension = fileName.substring(dot).removePrefix("."),
                names = candidates.map { it.substringAfterLast('/') }
            ) { output ->
                val count = ContentDigest.ContentCount()
                val _ = copyInto(withWriteTimeout(output).counted(count))
                val downloaded = count.end()
                digest = downloaded
                sameThere = sameContentUnder(location, candidates, downloaded)
                if (sameThere != null) throw AlreadySavedException()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") ended: Exception) { // thrown on, unless the same picture is there
            val same = sameThere ?: throw ended
            records?.remember(normalizedUrl, same.relativePath, same.digest)
            return alreadySaved(same)
        }
        val written = checkNotNull(digest)
        // The commit: told before the first point a cancel can end the call at.
        val saved = SavedMediaFile(
            fileName = savedAs.substringAfterLast('/'),
            relativePath = savedAs,
            mediaType = mediaType,
            byteSize = written.size,
            savedAtEpochMillis = savedAt
        ).also(whenWritten)
        records?.remember(normalizedUrl, savedAs, written)
        return saved
    }

    /** The first of [candidates] that holds [content]; looked for up to the first free name. */
    private suspend fun sameContentUnder(location: SaveLocation, candidates: List<String>, content: ContentDigest): ProvenContent? {
        for (candidate in candidates) {
            when (fileSystem.presence(location, candidate)) {
                FilePresence.Missing -> return null
                FilePresence.Exists -> fileSystem.proveContent(location, candidate, content)?.let { return it }
                is FilePresence.Unknown -> Unit
            }
        }
        return null
    }

    /** Ends the writing of a download that is there already; its hidden file goes, nothing is published. */
    private class AlreadySavedException : Exception("the same content is there already")

    private fun alreadySaved(proof: ProvenContent) = SavedMediaFile(
        fileName = proof.relativePath.substringAfterLast('/'),
        relativePath = proof.relativePath,
        mediaType = resolveSavedMediaType(proof.relativePath.substringAfterLast('.', "").lowercase(), null),
        byteSize = proof.digest.size,
        savedAtEpochMillis = Clock.System.now().toEpochMilliseconds(),
        earlierCopy = proof
    )

    private fun withWriteTimeout(output: FileWriteSink) = object : FileWriteSink {
        override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
            val completed = withTimeoutOrNull(WRITE_TIMEOUT_MILLIS) {
                output.write(bytes, offset, length)
                true
            } ?: false
            check(completed) { "Save aborted: timed out while writing media chunk" }
        }
    }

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
     * Streams [source] into the sink it is given and answers the size. An empty or short payload fails inside the write,
     * so what was written is never published. Reads nothing before the sink is there. Ends when nothing comes for
     * [READ_IDLE_TIMEOUT_MILLIS] or the size limit is reached; a large video over a slow line takes the time it takes
     * (it was cut off after 15 minutes, and began again from its first byte).
     */
    private fun payloadCopy(
        source: MediaSaveSource,
        declaredSize: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): suspend (FileWriteSink) -> Long = { sink ->
        val buffer = ByteArray(STREAM_READ_BUFFER_BYTES)
        var totalBytesRead = 0L
        var zeroReadCount = 0
        var loopCount = 0L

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

            sink.write(buffer, 0, read)
            totalBytesRead = requiredSize
            // The shared original store downloads outside this call: what it hands over is told here.
            coroutineContext[SilenceLimit]?.heard()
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
        totalBytesRead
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
    /** Set when nothing was written: the file that was there, read and found to hold exactly this picture. */
    val earlierCopy: ProvenContent? = null
) {
    /** True when this picture was there already ([earlierCopy] is the proof; a file of the same name is none). */
    val alreadySaved: Boolean get() = earlierCopy != null
}

enum class SavedMediaType {
    IMAGE,
    VIDEO
}
