package com.valoser.futacha.shared.media.video

import androidx.compose.ui.graphics.ImageBitmap
import com.valoser.futacha.shared.media.edit.EditRaster
import com.valoser.futacha.shared.media.edit.imageEditBitmap
import com.valoser.futacha.shared.media.video.model.*
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/** One decoded editor frame. Masks render onto it repeatedly; only a new time decodes again. */
internal interface VideoPreviewFrame {
    val timeUs: Long
    suspend fun render(document: MosaicDocument): ImageBitmap
    fun close()
}

/** Android/desktop keep the decoded ARGB pixels and apply the shared shader-equivalent renderer. */
internal class RasterVideoPreviewFrame(
    override val timeUs: Long, private val raster: EditRaster, private val renderTimeUs: Long = timeUs
) : VideoPreviewFrame {
    override suspend fun render(document: MosaicDocument): ImageBitmap =
        imageEditBitmap(renderVideoPreview(raster, document, renderTimeUs))
    override fun close() {}
}


internal suspend fun previewDeviceVideo(path: String, info: VideoEditInfo, timeUs: Long, document: MosaicDocument): ImageBitmap {
    var frame: VideoPreviewFrame? = null
    try {
        decodeDeviceVideoPreviewFrame(path, info, timeUs) { frame = it }
        return checkNotNull(frame) { "動画のコマを読み取れません" }.render(document)
    } finally { frame?.close() }
}

/**
 * The editor's last decoded frame. A mask/box change re-renders it without decoding again
 * (or taking the source file); only a new time decodes. Frames are used and released under
 * one lock, so a cancelled render still inside native code never loses its frame.
 */
internal class VideoPreviewFrameCache {
    private val mutex = Mutex()
    private var frame: VideoPreviewFrame? = null
    private var closed = false
    @kotlin.concurrent.Volatile private var decodedTimeUs: Long? = null

    /** Whether [render] at [timeUs] can skip decoding; a hint for the spinner only. */
    fun has(timeUs: Long): Boolean = decodedTimeUs == timeUs

    suspend fun render(
        timeUs: Long, document: MosaicDocument, decode: suspend (adopt: (VideoPreviewFrame) -> Unit) -> Unit
    ): ImageBitmap = mutex.withLock {
        check(!closed) { "プレビューは終了しました" }
        if (frame?.timeUs != timeUs) {
            decodedTimeUs = null
            frame?.close(); frame = null
            decode { adopted -> frame?.close(); frame = adopted }
        }
        val current = checkNotNull(frame?.takeIf { it.timeUs == timeUs }) { "動画のコマを読み取れません" }
        decodedTimeUs = timeUs
        withContext(Dispatchers.Default) { current.render(document) }
    }

    /** Safe from composition disposal: an in-flight render finishes before its frame is released. */
    fun close() {
        videoPreviewCleanup.launch {
            mutex.withLock { closed = true; decodedTimeUs = null; frame?.close(); frame = null }
        }
    }
}

private val videoPreviewCleanup = CoroutineScope(SupervisorJob() + Dispatchers.Default)


internal fun validateVideoEditDocument(document: MosaicDocument, info: VideoEditInfo) {
    require(document.regions.isNotEmpty()) { "モザイクか黒塗りの範囲を追加してください" }
    require(document.review?.confirmed != false) { "解析した区間の確認が必要です" }
    require(document.regions.none { it.hasEmptyActiveMask() }) { "空の輪郭があります" }
    require(document.regions.all { it.startUs < info.frames.durationUs && it.endUs <= info.frames.durationUs }) { "範囲の時刻が動画の外です" }
    require(!info.hdr) { "現在はSDR動画に対応しています。HDR動画は編集できません" }
}

/** Native exporters write only inside the owned session directory; failure never publishes a file. */
internal suspend fun VideoEditSource.export(
    context: android.content.Context?, fileSystem: FileSystem, info: VideoEditInfo, document: MosaicDocument, onProgress: (Float) -> Unit
): EditedVideo {
    var output: EditedVideo? = null
    try {
        return useFile { input ->
            validateVideoEditDocument(document, info)
            // Decide preservability before the encoder writes anything (B-6).
            requirePreservableVideoMetadata(input)
            currentCoroutineContext().ensureActive(); checkActive()
            // Made empty here, under a name no other file has: the encoder then fills this file, and a failure removes only it.
            val made = EditedVideo.reserve(java.io.File(input.substringBeforeLast('/')), Clock.System.now().toEpochMilliseconds())
            output = made
            val target = made.path
            exportDeviceVideo(context, input, info, document, target, onProgress)
            currentCoroutineContext().ensureActive(); checkActive()
            preserveEditedVideoMetadata(input, target, document.regions.size)
            currentCoroutineContext().ensureActive(); checkActive()
            verifyVideoEditTiming(info, inspectDeviceVideo(target))
            made
        }
    } catch (failure: Throwable) {
        try { withContext(NonCancellable) { output?.let { fileSystem.delete(it.path).getOrThrow() } } }
        catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
        throw failure
    }
}

private const val VIDEO_EDIT_SAVE_NAME_TRIES = 50

internal suspend fun saveEditedVideo(source: VideoEditSource, fs: FileSystem, output: EditedVideo, location: SaveLocation,
    /**
     * The path of the video that took its name, told before a cancel can end the call (the read's way back from its
     * thread checks for one): the editor shows it as saved instead of saying nothing of a file that is there.
     */
    whenWritten: (String) -> Unit): String =
    source.useFile { input ->
        require(output.folder == input.substringBeforeLast('/')) { "別の動画の書き出し結果です" }
        val name = output.name
        fs.createDirectory(location, "edited_videos").getOrThrow()
        val stem = name.removeSuffix(EditedVideo.EXTENSION)
        // A file of its own first, then the plain name if free, else the next free one: an earlier save is never
        // replaced or removed, whatever a lookup answered (see writeNewFile).
        fs.readByteStream(output.path) { reader ->
            fs.writeNewFile(location, "edited_videos", stem, "mp4",
                listOf(name) + (2..VIDEO_EDIT_SAVE_NAME_TRIES).map { "$stem-$it.mp4" }) { sink ->
                val buffer = ByteArray(VIDEO_EDIT_COPY_BUFFER)
                while (true) {
                    currentCoroutineContext().ensureActive(); source.checkActive()
                    val count = reader.read(buffer)
                    if (count == -1) break
                    check(count in 1..buffer.size)
                    sink.write(buffer, length = count)
                }
                // The source's final permit check is part of the save: a save stopped here leaves nothing.
                currentCoroutineContext().ensureActive(); source.checkActive()
            }.also(whenWritten)
        }.getOrThrow()
    }
