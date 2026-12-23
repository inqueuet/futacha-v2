package com.valoser.futacha.shared.ui.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.media.MediaFeature
import com.valoser.futacha.shared.media.video.*
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.image.*
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.picker.rememberDeviceVideoPicker

internal val LocalLaunchDeviceVideoEditor = staticCompositionLocalOf<(() -> Unit)?> { null }
/** The state of an edit that is kept: the document and the export result made from it. */
private class VideoEditState(val document: com.valoser.futacha.shared.media.video.model.MosaicDocument, val output: com.valoser.futacha.shared.media.video.EditedVideo?)

/** The open edit. It owns [source]: exactly one of [close] and [letGo] ends it, after what was still to be kept. */
private class ActiveVideoEditor(
    val source: VideoEditSource,
    private val keeper: NewestKept<VideoEditState>,
    val initialDocument: com.valoser.futacha.shared.media.video.model.MosaicDocument? = null,
    val initialOutput: com.valoser.futacha.shared.media.video.EditedVideo? = null,
) {
    private val finished = CompletableDeferred<Unit>()
    suspend fun awaitEnd() = finished.await()
    fun keep(state: VideoEditState) = keeper.keep(state)

    /** The person closed the edit, or turned the editor off: its folder goes. */
    fun close() {
        val source = source
        val _ = keeper.end { source.close() }
        val _ = finished.complete(Unit)
    }

    /** The screen goes (the activity is made again): a kept edit's folder stays for the next one, which names it. */
    fun letGo() {
        val source = source
        val _ = keeper.letGo { source.letGo() }
        val _ = finished.complete(Unit)
    }
}

private fun videoEditKeeper(lastingWork: com.valoser.futacha.shared.ui.LastingWork, fileSystem: FileSystem, source: VideoEditSource) =
    NewestKept<VideoEditState>(lastingWork, begin = { true }, write = { state ->
        val text = withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
            com.valoser.futacha.shared.media.video.model.MosaicDocumentCodec.encode(state.document)
        }
        VideoEditSession.keep(
            fileSystem, source.workDirectory, source.path.substringAfterLast('/'), source.displayName, text, state.output,
        )
            // Not kept: the edit goes on as before, without the safety net.
            .onFailure { com.valoser.futacha.shared.util.Logger.e("VideoEdit", "The edit could not be kept", it) }
    })

private const val VIDEO_EDIT_STILL_OPEN_MESSAGE = "編集中の動画があるため、選んだ動画は開きませんでした。いまの編集を終えてから、もう一度選んでください"
private const val VIDEO_EDIT_RESTORING_MESSAGE = "前の動画の編集を開いています。少し待ってから、もう一度押してください"

/** How long a kept video edit no screen names again stays. */
private const val KEPT_VIDEO_EDIT_DAYS = 7

/** The edit kept in [folder], opened again; null when nothing is kept there. A failure throws, and the folder stays. */
private suspend fun openKeptVideoEdit(
    files: FileSystem, folder: String, gate: com.valoser.futacha.shared.media.MediaFeatureGate, lastingWork: com.valoser.futacha.shared.ui.LastingWork,
): ActiveVideoEditor? {
    val kept = VideoEditSession.read(files, folder).getOrThrow() ?: return null
    val document = kept.document?.let { text ->
        withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
            com.valoser.futacha.shared.media.video.model.MosaicDocumentCodec.decode(text).getOrThrow()
        }
    }
    val permit = checkNotNull(gate.permit(MediaFeature.VIDEO_EDITOR)) { "動画編集は無効になりました" }
    val source = VideoEditSource.resume(files, folder, kept.fileName, kept.displayName, gate, permit)
    VideoEditSession.openedAgain(files, folder)
        .onFailure { com.valoser.futacha.shared.util.Logger.w("VideoEdit", "An opened edit keeps its older time: ${it.message}") }
    return ActiveVideoEditor(source, videoEditKeeper(lastingWork, files, source), document, kept.output)
}

@Composable
internal fun DeviceVideoEditingHost(fileSystem: FileSystem?, stateStore: AppStateStore, content: @Composable () -> Unit) {
    val gate = LocalMediaFeatureGate.current
    val enabled = LocalMediaFeatureSettings.current.videoEditorEnabled
    var active by remember { mutableStateOf<ActiveVideoEditor?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // The edit's work folder, saved with the screen: the process may end while the folder picker shows, and the edit
    // comes back from what it kept there (VideoEditSession). Before, the mosaics and the export result were lost.
    var keptFolder by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = com.valoser.futacha.shared.util.BoundedSavedNullableText) {
        mutableStateOf<String?>(null)
    }
    val cacheRoot = androidx.compose.ui.platform.LocalContext.current.cacheDir.absolutePath
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    // A kept edit that could not be opened: its folder stays until the person tries again or gives it up.
    var unopened by remember { mutableStateOf<UnopenedEdit?>(null) }
    var openAttempt by remember { mutableIntStateOf(0) }
    // From the start until the kept edit this screen names was read (opened, not there, or found unreadable).
    var restoring by remember { mutableStateOf(keptFolder != null) }
    fun close() { active?.close(); active = null; keptFolder = null; restoring = false }
    val picker = rememberDeviceVideoPicker(fileSystem, gate, onSelected = { source ->
        val files = checkNotNull(fileSystem) { "動画を開けません" }
        // The edit kept from before is opened first: it was put over the video just chosen, or that video over it.
        snapshotFlow { restoring }.first { !it }
        if (active != null) {
            source.close()
            error = VIDEO_EDIT_STILL_OPEN_MESSAGE
            return@rememberDeviceVideoPicker
        }
        val editor = ActiveVideoEditor(source, videoEditKeeper(lastingWork, files, source))
        active = editor
        keptFolder = source.workDirectory
        unopened = null
        editor.awaitEnd()
    }, onBusy = { busy = it }, onError = { error = it })
    val switch = rememberMediaFeatureSwitch(MediaFeature.VIDEO_EDITOR)
    LaunchedEffect(fileSystem, gate, switch, openAttempt) {
        if (switch != com.valoser.futacha.shared.media.MediaFeatureSwitch.ON) return@LaunchedEffect
        val files = fileSystem ?: return@LaunchedEffect
        val videoGate = gate ?: return@LaunchedEffect
        val folder = keptFolder
        if (folder != null && active == null) com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            openKeptVideoEdit(files, folder, videoGate, lastingWork)
        }.onSuccess { editor ->
            when {
                editor == null -> if (keptFolder == folder) keptFolder = null
                active == null && keptFolder == folder -> active = editor
                else -> editor.close() // another video took its place meanwhile
            }
        }.onFailure { failure ->
            com.valoser.futacha.shared.util.Logger.e("VideoEdit", "The kept edit could not be opened; it stays kept", failure)
            if (keptFolder == folder) unopened = UnopenedEdit.Asked
        }
        restoring = false
        // Kept edits no screen will name again (their saved state went with the task) go after their days.
        val cutoff = kotlin.time.Clock.System.now().toEpochMilliseconds() - KEPT_VIDEO_EDIT_DAYS * 86_400_000L
        VideoEditSession.removeKeptOlderThan(files, cacheRoot, cutoff, named = keptFolder)
            .onFailure { com.valoser.futacha.shared.util.Logger.e("VideoEdit", "Old kept edits stay until the next start", it) }
    }
    LaunchedEffect(switch) {
        if (switch == com.valoser.futacha.shared.media.MediaFeatureSwitch.OFF) { close(); error = null; unopened = null }
    }
    DisposableEffect(Unit) { onDispose { active?.letGo() } }
    val launch: (() -> Unit)? = if (enabled && fileSystem != null && gate != null) {
        { if (restoring) error = VIDEO_EDIT_RESTORING_MESSAGE
            // One left for later is asked about first: the video chosen next took its name, and nothing led to it again.
            else if (unopened != null) unopened = UnopenedEdit.Asked
            else if (!busy && active == null) gate.permit(MediaFeature.VIDEO_EDITOR)?.let(picker.launch) }
    } else null
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalLaunchDeviceVideoEditor provides launch, content = content)
        if (busy && enabled) VideoLoadingBar(picker.cancel)
    }
    if (enabled && fileSystem != null) active?.let { editor ->
        key(editor) {
            VideoEditorDialog(
                editor.source, fileSystem, stateStore, { close() },
                initialDocument = editor.initialDocument,
                initialOutput = editor.initialOutput,
                onKeep = { document, output -> editor.keep(VideoEditState(document, output)) },
            )
        }
    }
    if (enabled && unopened == UnopenedEdit.Asked) KeptEditNotOpenedDialog(
        onRetry = { unopened = null; restoring = true; openAttempt++ },
        onLater = { unopened = UnopenedEdit.Later },
        onDiscard = {
            val folder = keptFolder
            keptFolder = null
            unopened = null
            if (folder != null && fileSystem != null) {
                val _ = lastingWork.launch {
                    VideoEditSession.discard(fileSystem, folder)
                        .onFailure { com.valoser.futacha.shared.util.Logger.w("VideoEdit", "The given up edit goes after its days: ${it.message}") }
                }
            }
        },
    )
    if (enabled) error?.let { message -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { error = null }, title = { Text("動画を開けませんでした") },
        text = { Text(message) }, confirmButton = { TextButton(onClick = { error = null }) { Text("閉じる") } }) } }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.VideoLoadingBar(onCancel: () -> Unit) {
    Surface(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding(), tonalElevation = 6.dp) {
        Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(24.dp)); Text("動画を読み込み中…", Modifier.weight(1f).padding(horizontal = 12.dp))
            TextButton(onClick = onCancel) { Text("キャンセル") }
        }
    }
}

@Composable
internal fun DeviceVideoEditorMenuItem(onDismissMenu: () -> Unit) {
    val launch = LocalLaunchDeviceVideoEditor.current ?: return
    DropdownMenuItem(text = { Text("動画編集") }, onClick = { onDismissMenu(); launch() }, modifier = Modifier.testTag("device-video-editor-menu"))
}

@Composable
internal fun DeviceVideoEditorSettings() {
    val settings = LocalMediaFeatureSettings.current
    val update = LocalMediaFeatureUpdater.current ?: return
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(Modifier.fillMaxWidth().testTag("video-editor-settings-toggle").toggleable(settings.videoEditorEnabled,
            enabled = !saving, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = { enabled -> scope.launch {
                saving = true; error = false
                try { update { it.copy(videoEditorEnabled = enabled) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = true }
                finally { saving = false }
            } }), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("動画編集を有効にする", Modifier.weight(1f))
            Switch(settings.videoEditorEnabled, onCheckedChange = null, enabled = !saving)
        }
        Text("端末内の動画を選び、時間と範囲を指定してモザイクや黒塗りを加えます。画像編集・プロンプト表示とは独立した機能です。", style = MaterialTheme.typography.bodySmall)
        LocalLaunchDeviceVideoEditor.current?.let { launch -> TextButton(onClick = launch) { Text("動画を選んで編集") } }
        if (error) Text("設定を保存できませんでした", color = MaterialTheme.colorScheme.error)
    }
}
