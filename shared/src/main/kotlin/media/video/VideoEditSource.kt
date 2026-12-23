package com.valoser.futacha.shared.media.video


import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.media.*
import com.valoser.futacha.shared.media.video.model.VideoFrameIndex
import com.valoser.futacha.shared.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random
import kotlin.time.Clock
import android.media.MediaExtractor
import android.media.MediaFormat
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val VIDEO_EDIT_MAX_BYTES = 1024L * 1024 * 1024
internal const val VIDEO_EDIT_COPY_BUFFER = 256 * 1024

internal enum class VideoContainer { ISO_MEDIA, WEBM }

/** Container sniffing is only an early rejection; the platform must also find a video track. */
internal fun editableVideoContainer(header: ByteArray): VideoContainer {
    require(header.size >= 12) { "動画ファイルが空か壊れています" }
    if (header[0] == 0x1a.toByte() && header[1] == 0x45.toByte() &&
        header[2] == 0xdf.toByte() && header[3] == 0xa3.toByte()) return VideoContainer.WEBM
    require(header.copyOfRange(4, 8).decodeToString() in setOf("ftyp", "moov", "free", "wide", "mdat")) {
        "MP4・MOV・WebMの動画を選択してください"
    }
    return VideoContainer.ISO_MEDIA
}

/** The source file belongs to this editing session. It never points at the user's original. */
internal class VideoEditSource private constructor(
    val path: String,
    val displayName: String,
    val byteSize: Long,
    val container: VideoContainer,
    private val directory: String,
    private val fileSystem: FileSystem,
    private val gate: MediaFeatureGate,
    private val permit: MediaFeaturePermit
) {
    private val mutex = Mutex()
    private val closed = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** The work folder (the copy and what an export makes), where a kept edit writes its session (VideoEditSession). */
    internal val workDirectory: String get() = directory

    fun checkActive() {
        check(!closed.value && gate.isCurrent(permit)) { "動画編集は無効になりました" }
    }

    /** Close waits for readers/exporters, so a codec never loses its file underneath it. */
    suspend fun <T> useFile(block: suspend (String) -> T): T = mutex.withLock {
        checkActive()
        coroutineScope {
            val operation = this
            val monitor = launch(start = CoroutineStart.UNDISPATCHED) {
                gate.permits(MediaFeature.VIDEO_EDITOR).collect {
                    if (!gate.isCurrent(permit)) operation.cancel("動画編集は無効になりました")
                }
            }
            try {
                block(path).also { currentCoroutineContext().ensureActive(); checkActive() }
            } finally { monitor.cancel() }
        }
    }

    /**
     * Never throws: pickers call this from finally blocks of scopes without an
     * exception handler, where a failed delete used to crash the app. A work
     * directory that cannot be removed now is collected by the next process's
     * first import.
     */
    suspend fun close() = withContext(NonCancellable) {
        mutex.withLock {
            closed.value = true
            fileSystem.deleteRecursively(directory).onFailure {
                Logger.w("VideoEditSource", "Failed to delete video work directory $directory: ${it.message}")
            }
        }
        Unit
    }

    /**
     * The screen goes without the person closing the edit (the activity is made again): lets go of the file after its
     * readers, and leaves a kept edit's folder for the next screen. One that was never kept goes, as nothing names it.
     */
    suspend fun letGo() {
        val kept = runSuspendCatchingPreservingCancellation { VideoEditSession.isKept(fileSystem, directory) }.getOrElse { failure ->
            Logger.w("VideoEditSource", "Whether the edit is kept is not known; its folder stays for its days: ${failure.message}")
            true
        }
        if (!kept) return close()
        withContext(NonCancellable) { mutex.withLock { closed.value = true } }
    }

    companion object {
        /**
         * The source of a kept edit (VideoEditSession) brought back after the process ended: the copy in [directory] is
         * the one an earlier [import] made, checked again for its container. Closed as an imported one is.
         */
        internal suspend fun resume(
            fileSystem: FileSystem,
            directory: String,
            fileName: String,
            displayName: String,
            gate: MediaFeatureGate,
            permit: MediaFeaturePermit,
        ): VideoEditSource = withContext(AppDispatchers.io) {
            require(permit.feature == MediaFeature.VIDEO_EDITOR)
            check(gate.isCurrent(permit)) { "動画編集は無効になりました" }
            require(fileName.matches(Regex("input\\.(mp4|webm)"))) { "Not an imported copy" }
            val path = "$directory/$fileName"
            // Only the first 12 bytes are read (the container's mark) and the size is asked: the copy can be 1 GB.
            val size = fileSystem.getFileSize(path)
            require(size in 12..VIDEO_EDIT_MAX_BYTES) { "動画ファイルが空か壊れています" }
            val header = fileSystem.readByteStream(path) { input ->
                val bytes = ByteArray(12)
                var offset = 0
                while (offset < bytes.size) {
                    val count = input.read(bytes, offset, bytes.size - offset)
                    require(count > 0) { "動画ファイルが空か壊れています" }
                    offset += count
                }
                bytes
            }.getOrThrow()
            val container = editableVideoContainer(header)
            VideoEditSource(fileSystem.resolveAbsolutePath(path), displayName.cutText(255), size,
                container, directory, fileSystem, gate, permit)
        }

        /**
         * The caller opens the selected device resource once, and closes it in finally/use. [expectedBytes] is the size
         * its provider told, or null when it told none: a copy that ends before it was cut off and is not a video to
         * edit, even where its beginning can be played. A longer one is taken (a size told may be an estimate or that
         * of an earlier state); how it is read is checked when it is opened.
         */
        suspend fun import(
            fileSystem: FileSystem,
            cacheDirectory: String,
            displayName: String,
            reader: FileReadSource,
            gate: MediaFeatureGate,
            permit: MediaFeaturePermit,
            expectedBytes: Long?,
            maxBytes: Long = VIDEO_EDIT_MAX_BYTES,
            onProgress: (Long) -> Unit = {}
        ): VideoEditSource {
            var transferred: VideoEditSource? = null
            try {
                return withContext(AppDispatchers.io) {
                    require(permit.feature == MediaFeature.VIDEO_EDITOR)
                    require(maxBytes in 12..VIDEO_EDIT_MAX_BYTES)
                    fun validate() { check(gate.isCurrent(permit)) { "動画編集は無効になりました" } }
                    validate()
                    // The sessions of an earlier process go before the first of this one (never while one may be in use).
                    AbandonedSessions.videoEdits.beforeFirstSession(fileSystem, cacheDirectory) {}
                    currentCoroutineContext().ensureActive(); validate()
                    val id = "${Clock.System.now().toEpochMilliseconds()}-${Random.nextLong().toULong().toString(36)}"
                    val directory = "${cacheDirectory.trimEnd('/')}/device-video-$id"
                    var published = false
                    try {
                        fileSystem.createDirectory(directory).getOrThrow()
                        val header = ByteArray(12)
                        var offset = 0
                        while (offset < header.size) {
                            currentCoroutineContext().ensureActive(); validate()
                            val count = reader.read(header, offset, header.size - offset)
                            require(count in 1..(header.size - offset)) { "動画ファイルが空か壊れています" }
                            offset += count
                        }
                        val container = editableVideoContainer(header)
                        // AVFoundation requires a recognized file type; bytes remain completely unchanged.
                        val path = "$directory/input.${if (container == VideoContainer.WEBM) "webm" else "mp4"}"
                        var total = 12L
                        fileSystem.writeByteStream(path) { sink ->
                            sink.write(header)
                            val buffer = ByteArray(VIDEO_EDIT_COPY_BUFFER)
                            while (true) {
                                currentCoroutineContext().ensureActive(); validate()
                                val count = reader.read(buffer)
                                if (count == -1) break
                                check(count in 1..buffer.size) { "動画の読み込みが停止しました" }
                                check(count <= maxBytes - total) { "動画のサイズ上限を超えています（最大1GB）" }
                                sink.write(buffer, length = count)
                                total += count
                                onProgress(total)
                            }
                            check(expectedBytes == null || total >= expectedBytes) { VIDEO_CUT_SHORT_MESSAGE }
                        }.getOrThrow()
                        currentCoroutineContext().ensureActive(); validate()
                        VideoEditSource(fileSystem.resolveAbsolutePath(path), displayName.cutText(255), total,
                            container, directory, fileSystem, gate, permit).also { transferred = it; published = true }
                    } finally {
                        // Keep the original failure; a cleanup error must not replace it.
                        if (!published) withContext(NonCancellable) {
                            fileSystem.deleteRecursively(directory).onFailure {
                                Logger.w("VideoEditSource", "Failed to delete unpublished video session: ${it.message}")
                            }
                        }
                    }
                }
            } catch (failure: Throwable) {
                // withContext can cancel while handing an already-created resource back to the caller.
                cleanUpAfter(failure) { transferred?.close() }
                throw failure
            }
        }
    }
}

internal const val VIDEO_CUT_SHORT_MESSAGE = "動画を途中までしか読み込めませんでした。もう一度選んでください"

/** Presentation order, upright dimensions and audio presence are inspected without prompt parsing. */
internal data class VideoEditInfo(
    val width: Int,
    val height: Int,
    val frames: VideoFrameIndex,
    val hasAudio: Boolean,
    val hdr: Boolean,
    val rotationDegrees: Int
) {
    init { require(width > 0 && height > 0 && rotationDegrees in setOf(0, 90, 180, 270)) }
}


/** PTS are collected in decode order by extractors; normalize only ordering, never frame spacing. */
internal fun buildVideoFrameIndex(timestamps: List<Long>, reportedDurationUs: Long): VideoFrameIndex {
    require(timestamps.isNotEmpty() && timestamps.size <= VideoFrameIndex.MAX_FRAMES) { "映像フレームを読み取れません" }
    require(timestamps.all { it >= 0 }) { "動画のフレーム時刻が不正です" }
    val sorted = timestamps.sorted()
    // Duplicate presentation timestamps cannot support unambiguous stepping or verified export.
    require(sorted.zipWithNext().all { (a, b) -> a < b }) { "同じ時刻の映像フレームが重複しています" }
    val last = sorted.last()
    val lastDuration = if (sorted.size > 1) last - sorted[sorted.lastIndex - 1] else 33_333L
    require(last <= Long.MAX_VALUE - lastDuration) { "動画の長さが不正です" }
    val end = if (reportedDurationUs > last) reportedDurationUs else last + lastDuration
    return VideoFrameIndex(sorted.toLongArray(), end)
}

internal fun verifyVideoEditTiming(before: VideoEditInfo, after: VideoEditInfo) {
    require(before.width == after.width && before.height == after.height) { "保存動画の解像度が元動画と一致しません" }
    require(before.hasAudio == after.hasAudio) { "音声の引き継ぎを確認できません" }
    val a = before.frames; val b = after.frames
    require(a.size == b.size) { "保存動画のフレーム数が元動画と一致しません" }
    val startA = a.timeAt(0); val startB = b.timeAt(0)
    require(kotlin.math.abs((a.durationUs - startA) - (b.durationUs - startB)) <= 1000) { "保存動画の長さが元動画と一致しません" }
    require((0 until a.size).all { kotlin.math.abs((a.timeAt(it) - startA) - (b.timeAt(it) - startB)) <= 1000 }) {
        "保存動画のフレーム時刻が元動画と一致しません"
    }
}

internal suspend fun inspectDeviceVideo(path: String): VideoEditInfo = withContext(AppDispatchers.io) {
    require(path.startsWith('/')) { "端末内の動画を選択してください" }
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(path)
        val formats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
        val videoTracks = formats.indices.filter { formats[it].getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        require(videoTracks.size == 1) { "映像トラックが1つの動画を選択してください" }
        require(formats.count { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } <= 1) { "音声トラックが複数ある動画はまだ編集できません" }
        val track = videoTracks.single()
        val format = formats[track]
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
        val normalizedRotation = ((rotation % 360) + 360) % 360
        require(normalizedRotation in setOf(0, 90, 180, 270)) { "この動画の回転情報に対応していません" }
        val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
        val hdr = format.containsKey(MediaFormat.KEY_COLOR_TRANSFER) && format.getInteger(MediaFormat.KEY_COLOR_TRANSFER) in
            setOf(MediaFormat.COLOR_TRANSFER_ST2084, MediaFormat.COLOR_TRANSFER_HLG)
        val frames = readVideoMp4Timeline(path, duration) ?: run {
            extractor.selectTrack(track)
            val timestamps = ArrayList<Long>()
            while (extractor.sampleTime >= 0) {
                currentCoroutineContext().ensureActive()
                require(timestamps.size < VideoFrameIndex.MAX_FRAMES) { "この動画は長すぎるため編集できません" }
                timestamps += extractor.sampleTime
                if (!extractor.advance()) break
            }
            buildVideoFrameIndex(timestamps, duration)
        }
        VideoEditInfo(
            if (normalizedRotation % 180 == 0) width else height,
            if (normalizedRotation % 180 == 0) height else width,
            frames,
            formats.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }, hdr, normalizedRotation
        )
    } finally { extractor.release() }
}
