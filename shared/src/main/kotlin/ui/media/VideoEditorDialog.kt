@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.valoser.futacha.shared.ui.media

import com.valoser.futacha.shared.ui.util.pointerFraction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import com.valoser.futacha.shared.ui.ValueSlider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import coil3.compose.LocalPlatformContext
import com.valoser.futacha.shared.media.MediaFeature
import com.valoser.futacha.shared.media.mediaEditorFailureMessage
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.media.analysis.*
import com.valoser.futacha.shared.media.video.*
import com.valoser.futacha.shared.media.video.model.*
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.board.*
import com.valoser.futacha.shared.ui.toshiaki.ShareOutcome
import com.valoser.futacha.shared.ui.toshiaki.rememberCompatShareLauncher
import com.valoser.futacha.shared.ui.image.LocalMediaFeatureGate
import com.valoser.futacha.shared.util.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt
import com.valoser.futacha.shared.media.localMediaFileUri
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions

@Composable
internal fun VideoEditorDialog(
    source: VideoEditSource,
    fs: FileSystem,
    stateStore: AppStateStore,
    onDismiss: () -> Unit,
    /** Where the history starts: an edit brought back after the process ended (VideoEditSession). */
    initialDocument: MosaicDocument? = null,
    /** The export result of an edit brought back, still in its work folder. */
    initialOutput: com.valoser.futacha.shared.media.video.EditedVideo? = null,
    /** Keeps the edit when the app goes to the background (the folder picker, a call): the process may end there. */
    onKeep: ((document: MosaicDocument, output: com.valoser.futacha.shared.media.video.EditedVideo?) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalPlatformContext.current
    val history = remember { MosaicHistory(initialDocument ?: MosaicDocument()) }
    var document by remember { mutableStateOf(history.current) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<VideoEditInfo?>(null) }
    var time by remember { mutableLongStateOf(0L) }
    // Playback reports its position ~30 Hz. Only the time label and slider read it, so the
    // dialog root does not recompose per frame; stopping copies it back into [time].
    val playbackTime = remember { mutableLongStateOf(0L) }
    // The frame on screen and the time it is of, published together: an edit is made only on the frame it is drawn on.
    var preview by remember { mutableStateOf<ShownImage<VideoFrameDrawn>?>(null) }
    var previewReady by remember { mutableStateOf(false) }
    // A frame that could not be made: the spinner stops, the old frame is not left as if it were this one, and the same
    // time can be tried again.
    var previewFailed by remember { mutableStateOf(false) }
    var previewAttempt by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var phase by remember { mutableStateOf("") }
    var cancelling by remember { mutableStateOf(false) }
    var analysisStart by remember { mutableLongStateOf(0L) }
    var analysisEnd by remember { mutableLongStateOf(0L) }
    var detectionSettings by remember { mutableStateOf(DetectionSettings()) }
    var showDetection by remember { mutableStateOf(false) }
    var showModels by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf(MosaicMaskTool.MOVE) }
    var brush by remember { mutableFloatStateOf(.06f) }
    val models = LocalAnalysisModelStore.current
    val gate = LocalMediaFeatureGate.current
    var output by remember { mutableStateOf(initialOutput) }
    val latestKeep by rememberUpdatedState(onKeep)
    val latestOutput by rememberUpdatedState(output)
    val keepLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(keepLifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) latestKeep?.let { keep ->
                keep(history.current, latestOutput)
            }
        }
        keepLifecycle.addObserver(observer)
        onDispose { keepLifecycle.removeObserver(observer) }
    }
    val outputCheck = remember { VideoOutputCheck() }
    var editingPlayback by remember { mutableStateOf<VideoEditPlayback?>(null) }
    var playbackState by remember { mutableStateOf(VideoPlayerState.Buffering) }
    val editable = !working && editingPlayback == null
    // Moving between frames stays allowed; what draws or confirms on a frame waits until that frame is the one shown.
    val frameEditable = videoFrameEditable(editable, preview?.of?.atUs, time, previewFailed)
    // A confirm is of the frame on screen drawn with the masks as they are now, not only of the same time.
    val reviewConfirmable = frameEditable && preview?.isOf(VideoFrameDrawn(time, document.regions)) == true
    var discard by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Pair<SaveLocation, String>?>(null) }
    val persisted by stateStore.manualSaveLocation.collectAsStateWithLifecycle(initialValue = null)
    var chosen by remember { mutableStateOf<SaveLocation?>(null) }
    val location = chosen ?: persisted
    val directoryPicker = rememberDirectoryPickerLauncher(onDirectorySelected = { selected ->
        chosen = selected
        if (!stateStore.setManualSaveLocation(selected)) error = "保存先を設定に記録できませんでした。今回の保存には選んだ場所を使います。"
    }, use = com.valoser.futacha.shared.ui.board.FolderUse.SETTING)
    val share = rememberCompatShareLauncher()
    fun commit(value: MosaicDocument) { history.commit(value); document = history.current }
    // Editing resumes at the frame playback reached: the one the player tells as it pauses.
    fun stopPreview() {
        editingPlayback?.let { time = it.stop() }
        editingPlayback = null
    }
    fun close() { stopPreview(); if (document.regions.isNotEmpty() || working) discard = true else onDismiss() }
    fun analyse(operation: suspend (VideoEditInfo, MosaicDocument, (String, Float?) -> Unit) -> MosaicDocument) {
        val video = info ?: return
        if (!editable) return
        val permit = gate?.permit(MediaFeature.VIDEO_EDITOR) ?: return
        val snapshot = document
        working = true; cancelling = false; phase = "解析を準備しています"; progress = Float.NaN; error = null
        job = scope.launch {
            try {
                val result = operation(video, snapshot) { message, value -> phase = message; progress = value ?: Float.NaN }
                ensureActive(); source.checkActive()
                if (!gate.isCurrent(permit)) throw CancellationException("動画編集は無効になりました")
                commit(result)
                selectedId = result.regions.firstOrNull { region -> snapshot.regions.none { it.id == region.id } }?.id
                    ?: selectedId?.takeIf { id -> result.regions.any { it.id == id } }
                tool = MosaicMaskTool.MOVE
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Throwable) { error = mediaEditorFailureMessage(failure, "解析できませんでした。編集内容は変更していません") }
            finally { working = false; cancelling = false; phase = "" }
        }
    }
    LaunchedEffect(source) {
        try {
            info = source.useFile { inspectDeviceVideo(it).also { found -> require(!found.hdr) { "現在はSDR動画に対応しています。HDR動画は編集できません" } } }
            time = info!!.frames.timeAt(0)
            analysisStart = time; analysisEnd = info!!.frames.durationUs
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Throwable) { error = mediaEditorFailureMessage(failure, "動画を読み取れません") }
        finally { loading = false }
    }
    val previewFrames = remember(source) { VideoPreviewFrameCache() }
    DisposableEffect(previewFrames) { onDispose { previewFrames.close() } }
    LaunchedEffect(info, time, document, output, working, editingPlayback, previewAttempt) {
        val video = info ?: return@LaunchedEffect
        if (output != null || working || editingPlayback != null) return@LaunchedEffect
        val at = time; val masks = document
        // A mask/box edit keeps the decoded frame: no native decode, no spinner flicker.
        val decoded = previewFrames.has(at)
        if (!decoded) previewReady = false
        previewFailed = false
        try {
            // Native frame reads cannot always interrupt immediately; serialize them through the source.
            delay(if (decoded) 16 else 50)
            preview = ShownImage(VideoFrameDrawn(at, masks.regions), previewFrames.render(at, masks) { adopt ->
                source.useFile { decodeDeviceVideoPreviewFrame(it, video, at, adopt) }
            })
            previewReady = true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Throwable) {
            error = mediaEditorFailureMessage(failure, "プレビューを作れません")
            preview = null
            previewFailed = true
            previewReady = true
        }
    }
    // What is exported is what was seen: the frame on screen is drawn from these edits and drew (a preview still on its
    // way, or one that failed, left an older frame, and the export went with edits nobody had looked at).
    val shownIsCurrent = editingPlayback == null && !previewFailed && preview?.isOf(VideoFrameDrawn(time, document.regions)) == true
    FutachaAppLockAwareWindow { Dialog(onDismissRequest = { close() }, properties = mediaEditorDialogProperties()) {
        Surface(Modifier.fillMaxSize().testTag("video-editor")) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { close() }) { Text("戻る") }
                    Text(if (output == null) "動画編集" else "書き出し結果の確認", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (output == null) TextButton(enabled = info != null && document.regions.isNotEmpty() && editable && shownIsCurrent &&
                        document.review?.confirmed != false && document.regions.none { it.hasEmptyActiveMask() }, modifier = Modifier.testTag("video-editor-export"), onClick = {
                        val video = info ?: return@TextButton
                        working = true; progress = 0f; error = null; phase = "動画を書き出しています"; cancelling = false
                        job = scope.launch {
                            try { val made = source.export(context, fs, video, document) { progress = it }; outputCheck.newOutput(); output = made }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Throwable) { error = mediaEditorFailureMessage(failure, "動画を書き出せませんでした") }
                            finally { working = false; phase = ""; cancelling = false }
                        }
                    }) { Text("書き出して確認") }
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xff222222)), contentAlignment = Alignment.Center) {
                    // A video this device cannot play is told apart from a failed save; it can still be saved.
                    if (output != null && saved == null) PlatformVideoPlayer(localMediaFileUri(output!!.path), Modifier.fillMaxSize(),
                        onPlaybackError = { outputCheck.failedToPlay() })
                    else if (editingPlayback != null) EditedVideoPreview(source, editingPlayback!!,
                        Modifier.fillMaxSize().testTag("video-editor-playback"), onState = { playbackState = it },
                        onError = { error = it; stopPreview() })
                    else info?.let { video -> VideoEditCanvas(video, preview?.image, document, selectedId, time, frameEditable, tool, brush,
                        onPreview = { change -> document = change(document) }, onCommit = { commit(document) },
                        onCancel = { document = history.current }, onRefused = { error = it }, turns = { history.turns }) }
                    if (loading || working || (output == null && info != null &&
                        if (editingPlayback != null) playbackState.waitsForData else !previewReady)) CircularProgressIndicator()
                    // Nothing to see: tells tests the frame on screen is older than the edits (the confirm waits).
                    if (output == null && info != null && editingPlayback == null && !working && !previewFailed &&
                        preview?.isOf(VideoFrameDrawn(time, document.regions)) != true) Box(Modifier.testTag("video-editor-shown-older"))
                }
                Column(Modifier.fillMaxWidth().heightIn(max = 290.dp).testTag("video-editor-controls").verticalScroll(rememberScrollState()).padding(8.dp)) {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("video-editor-error")) }
                    if (previewFailed && output == null && !working) TextButton(
                        onClick = { error = null; previewAttempt++ }, modifier = Modifier.testTag("video-editor-preview-retry")
                    ) { Text("プレビューをもう一度作る") }
                    if (working) {
                        Text(if (cancelling) "取り消しています…" else phase, modifier = Modifier.testTag("video-editor-progress"))
                        if (progress.isFinite()) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton(enabled = !cancelling, onClick = { cancelling = true; job?.cancel() }, modifier = Modifier.testTag("video-editor-cancel")) { Text("処理をキャンセル") }
                    }
                    if (output != null) {
                        outputCheck.unplayable?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("video-editor-output-unplayable")) }
                        Text("再生して範囲と音声を確認し、保存してください。MP4で新規保存し、対応する元の生成情報と編集履歴を保持します。", style = MaterialTheme.typography.bodySmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("選択した保存先の edited_videos に保存", Modifier.weight(1f))
                            TextButton(onClick = directoryPicker, enabled = !working) { Text("保存先") }
                        }
                        Row {
                            TextButton(enabled = !working, onClick = {
                                val previous = output; output = null; outputCheck.newOutput()
                                scope.launch { previous?.let { fs.delete(it.path).onFailure { error = "前の書き出し結果を削除できません" } } }
                            }) { Text("編集に戻る") }
                            Button(enabled = !working && location != null && !requiresVisibleManualSaveDestination(location), onClick = {
                                val target = location ?: return@Button; val rendered = output ?: return@Button
                                working = true; progress = Float.NaN; error = null; phase = "動画を保存しています"; cancelling = false
                                job = scope.launch {
                                    // A video that took its name is shown as saved, also when the save is cancelled after.
                                    try { val path = saveEditedVideo(source, fs, rendered, target, whenWritten = { saved = target to it }); saved = target to path }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (failure: Throwable) { error = mediaEditorFailureMessage(failure, "保存できませんでした") }
                                    finally { working = false; phase = ""; cancelling = false }
                                }
                            }, modifier = Modifier.testTag("video-editor-save")) { Text("動画を保存") }
                        }
                    } else info?.let { video ->
                        val position = { if (editingPlayback != null) playbackTime.longValue else time }
                        VideoTimeLabel(video, position)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = !working, modifier = Modifier.testTag("video-editor-play-pause"), onClick = {
                                if (editingPlayback != null) stopPreview() else {
                                    error = null; playbackState = VideoPlayerState.Buffering
                                    val start = if (time >= video.frames.timeAt(video.frames.size - 1)) video.frames.timeAt(0) else time
                                    playbackTime.longValue = start
                                    editingPlayback = VideoEditPlayback(video, document, start,
                                        onPosition = { playbackTime.longValue = it }, onEnded = { stopPreview() })
                                }
                            }) { Text(if (editingPlayback == null) "編集内容を再生" else "止めて編集") }
                            if (editingPlayback != null) Text(if (playbackState.isPlaying) "再生中" else "再生を準備中…",
                                modifier = Modifier.testTag("video-editor-preview-state"), style = MaterialTheme.typography.bodySmall)
                        }
                        VideoTimeSlider(video, position, enabled = !working) { stopPreview(); time = it }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(enabled = editable, onClick = { time = video.frames.step(time, false) }) { Text("前のコマ") }
                            TextButton(enabled = editable, onClick = { time = video.frames.step(time, true) }) { Text("次のコマ") }
                            TextButton(enabled = editable && history.canUndo, onClick = { document = history.undo() }) { Text("戻す") }
                            TextButton(enabled = editable && history.canRedo, onClick = { document = history.redo() }) { Text("やり直す") }
                            TextButton(enabled = frameEditable && document.regions.size < MosaicDocument.MAX_REGIONS, modifier = Modifier.testTag("video-editor-add"), onClick = {
                                document.withNewRegion(endUs = video.frames.durationUs)?.let { (added, id) -> commit(added); selectedId = id }
                            }) { Text("範囲を追加") }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            document.regions.forEachIndexed { index, region -> FilterChip(selectedId == region.id, { selectedId = region.id; tool = MosaicMaskTool.MOVE },
                                label = { Text("範囲${index + 1}${region.label?.let { "・$it" }.orEmpty()}") }, enabled = editable,
                                modifier = Modifier.testTag("video-editor-region-${index + 1}")) }
                        }
                        VideoAnalysisControls(video, time, analysisStart, analysisEnd, document.regions.firstOrNull { it.id == selectedId },
                            editable, models != null && gate != null, onInterval = { start, end -> analysisStart = start; analysisEnd = end },
                            onDetect = { showDetection = true }, onModels = { showModels = true }, onTrack = { forward ->
                                val id = selectedId ?: return@VideoAnalysisControls
                                val anchor = time
                                analyse { found, snapshot, report -> trackVideoRegion(source, found, snapshot, id, anchor, forward, report) }
                            }, onContour = { interval ->
                                val id = selectedId ?: return@VideoAnalysisControls
                                val permit = gate?.permit(MediaFeature.VIDEO_EDITOR) ?: return@VideoAnalysisControls
                                val store = models ?: return@VideoAnalysisControls
                                val start = if (interval) analysisStart else time
                                val end = if (interval) analysisEnd else video.frames.endAfter(time)
                                analyse { found, snapshot, report -> VideoSensitiveAnalyser.contours(source, found, snapshot, setOf(id), start, end, store, gate, permit, report) }
                            })
                        VideoReviewControls(document, video, selectedId, time, editable, reviewConfirmable, onSeek = { time = video.frames.atOrBefore(it) },
                            onConfirm = { preview?.of?.let { shown -> document.reviewConfirmed(shown.regions)?.let { confirmed -> commit(confirmed) } } })
                        if (document.regions.any { it.hasEmptyActiveMask() }) Text("空の輪郭があります。塗り足すか枠全体に戻してから書き出してください。",
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("video-empty-mask"))
                        document.regions.firstOrNull { it.id == selectedId }?.let { region ->
                            VideoRegionControls(region, time, video, frameEditable, change = { change, finish ->
                                val value = document.update(region.id, change)
                                if (finish) commit(value) else document = value
                            }, finish = { commit(document) }, remove = {
                                commit(document.copy(regions = document.regions.filterNot { it.id == region.id }, review = document.review?.copy(confirmed = false)).withoutPassedTrackingIssues(video.frames)); selectedId = null
                            })
                            VideoContourControls(region, time, frameEditable, tool, brush, onTool = { tool = it }, onBrush = { brush = it },
                                onReset = {
                                    when (val reset = document.resetRegionMask(region.id, time)) {
                                        is MosaicMaskEdit.Done -> commit(reset.document)
                                        is MosaicMaskEdit.Full -> error = reset.message
                                    }
                                },
                                onMargin = { value -> document = document.update(region.id) { it.copy(maskMargin = value) } }, onFinish = { commit(document) })
                        }
                        Text("枠をドラッグして移動できます。位置・大きさの変更は現在のコマに記録し、間の位置を補間します。SDR動画をMP4で出力します。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    } }
    if (showDetection) DetectionOptionsDialog(detectionSettings, { detectionSettings = it }, onModels = { showModels = true },
        onDismiss = { showDetection = false }, onDetect = { settings ->
            showDetection = false
            val store = models ?: return@DetectionOptionsDialog
            val permit = gate?.permit(MediaFeature.VIDEO_EDITOR) ?: return@DetectionOptionsDialog
            val start = analysisStart; val end = analysisEnd
            analyse { video, snapshot, report -> VideoSensitiveAnalyser.detect(source, video, snapshot, start, end, settings, store, gate, permit, report) }
        }, video = true)
    if (showModels) AnalysisModelDialog(MediaFeature.VIDEO_EDITOR) { showModels = false }
    if (discard) FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { discard = false }, title = { Text("編集を終了しますか？") }, text = { Text("保存していない編集内容を破棄します。") },
        confirmButton = { TextButton(onClick = { job?.cancel(); onDismiss() }) { Text("破棄して終了") } }, dismissButton = { TextButton(onClick = { discard = false }) { Text("続ける") } }) }
    saved?.let { (target, path) -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss, title = { Text("編集した動画を保存しました") }, text = { Text(error ?: path) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }, dismissButton = { TextButton(onClick = { scope.launch {
            try {
                    error = when (share.share("", "video/mp4", fs.resolveSavedFile(target, path).getOrThrow())) {
                        ShareOutcome.Started -> null
                        ShareOutcome.Refused -> "このファイルは共有できません"
                        ShareOutcome.NotStarted -> "共有を始められませんでした"
                    }
                }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "共有できません" }
        } }) { Text("共有") } }) } }
}

@Composable
private fun VideoTimeLabel(info: VideoEditInfo, position: () -> Long) {
    Text("${videoTime(position() - info.frames.timeAt(0))} / ${videoTime(info.frames.durationUs - info.frames.timeAt(0))}",
        modifier = Modifier.testTag("video-editor-time"))
}

@Composable
private fun VideoTimeSlider(info: VideoEditInfo, position: () -> Long, enabled: Boolean, onSeek: (Long) -> Unit) {
    ValueSlider(position().toFloat(), { onSeek(info.frames.atOrBefore(it.toLong())) },
        valueRange = 0f..info.frames.timeAt(info.frames.size - 1).toFloat().coerceAtLeast(1f), enabled = enabled,
        modifier = Modifier.testTag("video-editor-timeline"))
}

@Composable
private fun VideoRegionControls(region: MosaicRegion, time: Long, info: VideoEditInfo, enabled: Boolean,
    change: ((MosaicRegion) -> MosaicRegion, Boolean) -> Unit, finish: () -> Unit, remove: () -> Unit) {
    Row(Modifier.testTag("video-region-controls").horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MosaicShape.entries.forEach { shape -> FilterChip(region.shape == shape, { change({ it.copy(shape = shape) }, true) }, label = { Text(if (shape == MosaicShape.RECTANGLE) "四角" else "楕円") }, enabled = enabled) }
        MosaicStyle.entries.forEach { style -> FilterChip(region.style == style, { change({ it.copy(style = style) }, true) }, label = { Text(if (style == MosaicStyle.BLACK) "黒塗り" else "モザイク") }, enabled = enabled) }
        TextButton(onClick = remove, enabled = enabled) { Text("削除") }
    }
    Text("適用：${videoTime((region.startUs - info.frames.timeAt(0)).coerceAtLeast(0))} 〜 ${videoTime(region.endUs - info.frames.timeAt(0))}${if (!region.activeAt(time)) "（このコマは範囲外）" else ""}")
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(enabled = enabled && time < region.endUs, onClick = { change({ it.copy(startUs = time) }, true) }) { Text("このコマから") }
        TextButton(enabled = enabled && info.frames.endAfter(time) > region.startUs, onClick = { change({ it.copy(endUs = info.frames.endAfter(time)) }, true) }) { Text("このコマまで") }
        TextButton(enabled = enabled, onClick = { change({ it.copy(startUs = 0, endUs = info.frames.durationUs) }, true) }) { Text("全区間") }
    }
    val bounds = region.boundsAt(time)
    Text("幅")
    ValueSlider(bounds.width, { value -> change({ it.withBounds(time, it.boundsAt(time).copy(width = value)) }, false) }, valueRange = .025f..1f, enabled = enabled, onValueChangeFinished = finish)
    Text("高さ")
    ValueSlider(bounds.height, { value -> change({ it.withBounds(time, it.boundsAt(time).copy(height = value)) }, false) }, valueRange = .025f..1f, enabled = enabled, onValueChangeFinished = finish)
    if (region.style == MosaicStyle.PIXELATE) {
        Text("粒度")
        ValueSlider(region.blockFraction, { value -> change({ it.copy(blockFraction = value) }, false) }, valueRange = .005f.. .2f, enabled = enabled, onValueChangeFinished = finish)
    }
}

@Composable
private fun VideoEditCanvas(info: VideoEditInfo, preview: ImageBitmap?, document: MosaicDocument, selected: String?, time: Long,
    enabled: Boolean, tool: MosaicMaskTool, brush: Float, onPreview: ((MosaicDocument) -> MosaicDocument) -> Unit, onCommit: () -> Unit,
    onCancel: () -> Unit, onRefused: (String) -> Unit, turns: () -> Int) {
    // Several pointer events can arrive before the next recomposition. Each step is applied by the
    // owner to its latest document, never to the composed [document], so no stroke segment is lost (B-10).
    val update by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onCommit)
    val cancel by rememberUpdatedState(onCancel)
    val refused by rememberUpdatedState(onRefused)
    val latestTurns by rememberUpdatedState(turns)
    fun paint(from: Offset, to: Offset) {
        val id = selected ?: return
        update { latest ->
            when (val step = latest.paintRegionMask(id, time, info.width, info.height, from.x, from.y, to.x, to.y, brush, tool == MosaicMaskTool.ERASE)) {
                is MosaicMaskEdit.Done -> step.document
                is MosaicMaskEdit.Full -> { refused(step.message); step.document }
            }
        }
    }
    // The gestures outlive a composition: they paint through the newest function (the video's size is not a key).
    val latestPaint by rememberUpdatedState { from: Offset, to: Offset -> paint(from, to) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val aspect = info.width.toFloat() / info.height
        val width = minOf(maxWidth, maxHeight * aspect); val height = width / aspect
        Canvas(Modifier.size(width, height).testTag("video-editor-canvas")
            // Moving and sizing the chosen region without touch (a screen reader or a switch); the region chips choose it.
            .semantics {
                customActions = regionStepActions(enabled, document.regions.size,
                    document.regions.any { it.id == selected && it.activeAt(time) }, onSelectNext = null,
                    onStep = { step -> selected?.let { id -> update { it.stepRegion(id, time, step) }; commit() } })
            }
            .pointerInput(selected, time, enabled, tool, brush) {
            if (enabled && tool != MosaicMaskTool.MOVE) detectTapGestures { position ->
                val point = pointerFraction(position.x, position.y, size) ?: return@detectTapGestures
                latestPaint(point, point); commit()
            }
        }.pointerInput(selected, time, enabled, tool, brush) {
            // An undo or a redo with another finger ends the drag: the rest of it changes nothing.
            var begunAt = 0
            if (enabled) detectDragGestures(onDragStart = { begunAt = latestTurns() }, onDragEnd = { if (begunAt == latestTurns()) commit() },
                // Taken by another gesture: the drag's changes are dropped, as the image editor does.
                onDragCancel = { cancel() }) { change, drag ->
                val id = selected ?: return@detectDragGestures
                change.consume()
                if (begunAt != latestTurns()) return@detectDragGestures
                if (tool == MosaicMaskTool.MOVE) {
                    val step = pointerFraction(drag.x, drag.y, size) ?: return@detectDragGestures
                    update { it.moveRegionBounds(id, time, step.x, step.y) }
                } else {
                    val from = pointerFraction(change.position.x - drag.x, change.position.y - drag.y, size) ?: return@detectDragGestures
                    val to = pointerFraction(change.position.x, change.position.y, size) ?: return@detectDragGestures
                    latestPaint(from, to)
                }
            }
        }) {
            preview?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())) }
            document.regions.filter { it.activeAt(time) }.forEach { r ->
                val b = r.boundsAt(time); val origin = Offset((b.centerX - b.width / 2) * size.width, (b.centerY - b.height / 2) * size.height)
                val dimensions = Size(b.width * size.width, b.height * size.height)
                val color = if (r.id == selected) Color.Yellow else Color.White
                if (r.shape == MosaicShape.ELLIPSE) drawOval(color, origin, dimensions, style = Stroke(2.dp.toPx()))
                else drawRect(color, origin, dimensions, style = Stroke(2.dp.toPx()))
            }
        }
    }
}
internal fun videoTime(timeUs: Long): String = "${timeUs / 60_000_000}:${(timeUs / 1_000_000 % 60).toString().padStart(2, '0')}.${(timeUs / 1000 % 1000).toString().padStart(3, '0')}"

/** What a preview frame was drawn from: the time it is of and the regions whose masks were drawn on it. */
internal data class VideoFrameDrawn(val atUs: Long, val regions: List<MosaicRegion>)

/**
 * Whether an edit that draws on or confirms a frame may be made: the editor takes edits ([editable]), the frame on screen
 * is the one at [timeUs] ([shownAtUs]), and its preview did not fail. Before, a new time drew its masks over the previous
 * frame while the new one was decoded, and an editor whose preview failed took edits on an empty screen: the person
 * chose what to hide looking at another frame.
 */
internal fun videoFrameEditable(editable: Boolean, shownAtUs: Long?, timeUs: Long, previewFailed: Boolean): Boolean =
    editable && !previewFailed && shownAtUs == timeUs
