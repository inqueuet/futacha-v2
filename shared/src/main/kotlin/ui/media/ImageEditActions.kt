package com.valoser.futacha.shared.ui.media

import androidx.compose.foundation.layout.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.media.MediaFeature
import com.valoser.futacha.shared.media.edit.*
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.board.rememberDirectoryPickerLauncher
import com.valoser.futacha.shared.ui.board.requiresVisibleManualSaveDestination
import com.valoser.futacha.shared.ui.toshiaki.ShareOutcome
import com.valoser.futacha.shared.ui.toshiaki.rememberCompatShareLauncher
import com.valoser.futacha.shared.ui.image.*
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.*
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.FolderUse

internal data class ImageEditHost(val fileSystem: FileSystem, val stateStore: AppStateStore)
internal val LocalLaunchDeviceImageEditor = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Device picker and editor survive closing the menu that launched them. */
/** What the picker brought back, with the permit it was opened for. */
private class ArrivedImagePick(val permit: String?, val image: Result<ImageData>)

@Composable
internal fun DeviceImageEditingHost(fileSystem: FileSystem?, stateStore: AppStateStore, content: @Composable () -> Unit) {
    val gate = LocalMediaFeatureGate.current
    val enabled = LocalMediaFeatureSettings.current.imageEditorEnabled
    // The pick waited for is saved with the screen (the permit as text): a screen, or a process, remade while the picker is
    // open still takes the picture the person chose, unless the editor was turned off since, and then it says so.
    var pendingPermit by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = com.valoser.futacha.shared.util.BoundedSavedNullableText) {
        mutableStateOf<String?>(null)
    }
    var arrived by remember { mutableStateOf<ArrivedImagePick?>(null) }
    var picked by remember { mutableStateOf<ImageData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    // The editing kept in a private folder (EditSessionFiles): only its id is saved with the screen, so a process that
    // ends while the folder picker shows brings the picture and the edits back. Before, both were lost.
    val sessions = remember(fileSystem) { fileSystem?.let(::EditSessionFiles) }
    var sessionId by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = com.valoser.futacha.shared.util.BoundedSavedNullableText) {
        mutableStateOf<String?>(null)
    }
    var restoredDocument by remember { mutableStateOf<ImageEditDocument?>(null) }
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    // Writes the open edit's kept copy. It outlives the screen: the last edit is kept also when the screen goes at once.
    var keeper by remember { mutableStateOf<NewestKept<ImageEditDocument>?>(null) }
    // A kept edit that could not be opened: it stays on the disk until the person tries again or gives it up.
    var unopened by remember { mutableStateOf<UnopenedEdit?>(null) }
    var openAttempt by remember { mutableIntStateOf(0) }
    fun keeperOf(files: EditSessionFiles, id: String, begin: suspend () -> Boolean) =
        NewestKept<ImageEditDocument>(lastingWork, begin, write = { document ->
            val text = withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { ImageEditDocumentCodec.encode(document) }
            files.keepDocument(id, text).onFailure { com.valoser.futacha.shared.util.Logger.e("ImageEdit", "An edit could not be kept", it) }
        })
    fun beginSession(image: ImageData) {
        val files = sessions ?: return
        val id = EditSessionFiles.newId()
        // Named before it is written: a process that ends meanwhile finds this session or none, never the one before.
        sessionId = id
        keeper = keeperOf(files, id) {
            files.begin(image, id)
                // Not kept: the editor goes on as before, without the safety net.
                .onFailure { com.valoser.futacha.shared.util.Logger.e("ImageEdit", "The editing could not be kept", it) }.isSuccess
        }
    }
    fun endSession() {
        val id = sessionId ?: return
        val writer = keeper
        sessionId = null
        keeper = null
        restoredDocument = null
        unopened = null
        val files = sessions ?: return
        // Cleared now: a folder that could not be removed goes at the next look for leftovers.
        val remove: suspend () -> Unit = { val _ = files.end(id) }
        val _ = writer?.end(remove) ?: lastingWork.launch { remove() }
    }
    DisposableEffect(Unit) { onDispose { val _ = keeper?.letGo() } }
    LaunchedEffect(sessions, openAttempt) {
        val files = sessions ?: return@LaunchedEffect
        // Sessions left by a process that ended go, but the one this screen still names (read back below).
        files.removeAllBut(sessionId).onFailure { com.valoser.futacha.shared.util.Logger.e("ImageEdit", "Old editing sessions stay", it) }
        val id = sessionId ?: return@LaunchedEffect
        if (picked != null) return@LaunchedEffect
        when (val answer = openKeptImageEdit(files, id)) {
            KeptImageEdit.Nothing -> if (sessionId == id) sessionId = null
            is KeptImageEdit.Whole -> if (sessionId == id && picked == null) {
                restoredDocument = answer.document
                keeper = keeperOf(files, id) { true }
                picked = answer.source
            }
            is KeptImageEdit.NotOpened -> {
                com.valoser.futacha.shared.util.Logger.e("ImageEdit", "The kept editing could not be opened; it stays kept", answer.cause)
                if (sessionId == id) unopened = UnopenedEdit.Asked
            }
        }
    }
    // Each callback reads the waited pick itself, where ResultWaitArchitectureTest sees the read.
    val picker = com.valoser.futacha.shared.ui.board.rememberAttachmentPickerLauncher(
        maxBytes = 32L * 1024 * 1024,
        onImageSelected = { image ->
            arrived = ArrivedImagePick(pendingPermit, Result.success(image))
            pendingPermit = null
        },
        onSelectionError = { message ->
            arrived = ArrivedImagePick(pendingPermit, Result.failure(IllegalStateException(message)))
            pendingPermit = null
        }
    )
    LaunchedEffect(arrived, gate) {
        val pick = arrived ?: return@LaunchedEffect
        val permit = gate?.permitForPicked(pick.permit, MediaFeature.IMAGE_EDITOR)
        pick.image.onSuccess { image ->
            if (picked == null && sessionId != null) {
                // An edit kept from before is named and not on the screen (still read, or not opened): it is not given up
                // for this picture.
                error = IMAGE_EDIT_KEPT_BEFORE_MESSAGE
                unopened = unopened?.let { UnopenedEdit.Asked }
            } else if (permit != null) {
                endSession()
                picked = image
                beginSession(image)
            } else error = "写真の編集の設定が変わったため、選んだ写真を開きませんでした。もう一度選んでください。"
        }.onFailure { error = it.message }
        arrived = null
    }
    // Only an "off" that was read ends the work: a screen made again stands before its settings are read.
    val switch = rememberMediaFeatureSwitch(MediaFeature.IMAGE_EDITOR)
    LaunchedEffect(switch) {
        if (switch == com.valoser.futacha.shared.media.MediaFeatureSwitch.OFF) { pendingPermit = null; picked = null; error = null; endSession() }
    }
    val launch: (() -> Unit)? = if (enabled && fileSystem != null && gate != null) {
        {
            // One left for later is asked about first: the picture chosen next took its place, and its folder went.
            if (unopened != null) unopened = UnopenedEdit.Asked
            else {
                val permit = gate.permit(MediaFeature.IMAGE_EDITOR)
                pendingPermit = permit?.let(gate::encode)
                if (permit != null) picker()
            }
        }
    } else null
    CompositionLocalProvider(LocalLaunchDeviceImageEditor provides launch) {
        DeviceVideoEditingHost(fileSystem, stateStore, content)
    }
    // Shown once the gate has the settings: the editor takes its permit as it opens and would find none before.
    val editable = enabled && switch == com.valoser.futacha.shared.media.MediaFeatureSwitch.ON
    if (editable && fileSystem != null) picked?.let { image ->
        val input = remember(image) { ImageEditInput(image) }
        ImageEditSaveDialog(
            input, ImageEditHost(fileSystem, stateStore),
            onDismiss = { picked = null; endSession() },
            initialDocument = restoredDocument,
            onCommitted = { document -> keeper?.keep(document) },
            onSaved = { endSession() },
        )
    }
    if (editable && unopened == UnopenedEdit.Asked) KeptEditNotOpenedDialog(
        onRetry = { unopened = null; openAttempt++ },
        onLater = { unopened = UnopenedEdit.Later },
        onDiscard = { endSession() },
    )
    error?.let { message -> FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = { error = null }, title = { Text("画像を開けませんでした") },
        text = { Text(message) }, confirmButton = { TextButton(onClick = { error = null }) { Text("閉じる") } }) } }
}

internal const val IMAGE_EDIT_KEPT_BEFORE_MESSAGE = "前の編集が残っているため、選んだ写真は開きませんでした。前の編集を終えてから、もう一度選んでください。"

/** A kept edit that could not be opened, until it opens or is given up: asked about now, or left for later (still kept). */
internal enum class UnopenedEdit { Asked, Later }

/** What the kept session holds: "could not be opened" (read, or damaged) is no "nothing" and no empty edit. */
internal sealed interface KeptImageEdit {
    /** [document] null: no edit was made yet. */
    class Whole(val source: ImageData, val document: ImageEditDocument?) : KeptImageEdit
    data object Nothing : KeptImageEdit
    class NotOpened(val cause: Throwable) : KeptImageEdit
}

internal suspend fun openKeptImageEdit(files: EditSessionFiles, id: String): KeptImageEdit {
    val kept = files.read(id).getOrElse { return KeptImageEdit.NotOpened(it) } ?: return KeptImageEdit.Nothing
    val document = kept.document?.let { text ->
        withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { ImageEditDocumentCodec.decode(text) }
            .getOrElse { return KeptImageEdit.NotOpened(it) }
    }
    return KeptImageEdit.Whole(kept.source, document)
}

/** A kept edit that could not be opened: nothing of it is removed or written over unless the person says so. */
@Composable
internal fun KeptEditNotOpenedDialog(onRetry: () -> Unit, onLater: () -> Unit, onDiscard: () -> Unit) {
    FutachaAppLockAwareWindow {
        AlertDialog(
            onDismissRequest = onLater,
            title = { Text("編集の途中を開けませんでした") },
            text = { Text("前回の編集内容は端末に残しています。もう一度開くか、破棄するかを選んでください。") },
            confirmButton = { TextButton(onClick = onRetry) { Text("もう一度開く") } },
            dismissButton = {
                Row {
                    TextButton(onClick = onDiscard) { Text("破棄する") }
                    TextButton(onClick = onLater) { Text("あとで") }
                }
            },
        )
    }
}

@Composable
internal fun DeviceImageEditorMenuItem(onDismissMenu: () -> Unit) {
    val launch = LocalLaunchDeviceImageEditor.current ?: return
    DropdownMenuItem(text = { Text("画像編集") }, onClick = { onDismissMenu(); launch() },
        modifier = Modifier.testTag("device-image-editor-menu"))
}

@Composable
internal fun DeviceImageEditorSettings() {
    val settings = LocalMediaFeatureSettings.current
    val update = LocalMediaFeatureUpdater.current ?: return
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(Modifier.fillMaxWidth().testTag("image-editor-settings-toggle")
            .toggleable(value = settings.imageEditorEnabled, enabled = !saving,
                role = androidx.compose.ui.semantics.Role.Switch, onValueChange = { enabled ->
                    scope.launch {
                        saving = true; error = false
                        try { update { it.copy(imageEditorEnabled = enabled) } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = true }
                        finally { saving = false }
                    }
                }), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("画像編集を有効にする", Modifier.weight(1f))
            Switch(settings.imageEditorEnabled, onCheckedChange = null, enabled = !saving)
        }
        Text("端末内の画像を選んで、モザイクや黒塗りを加えます。プロンプト表示とは独立した機能です。", style = MaterialTheme.typography.bodySmall)
        LocalLaunchDeviceImageEditor.current?.let { launch -> TextButton(onClick = launch) { Text("画像を選んで編集") } }
        if (error) Text("設定を保存できませんでした", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun ImageEditSaveDialog(
    input: ImageEditInput,
    host: ImageEditHost,
    onDismiss: () -> Unit,
    initialDocument: ImageEditDocument?,
    onCommitted: (ImageEditDocument) -> Unit,
    /** The edited picture is saved: the kept session is no longer needed. */
    onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val gate = LocalMediaFeatureGate.current ?: return
    val permit = remember(input) { gate.permit(MediaFeature.IMAGE_EDITOR) } ?: return
    val persisted by host.stateStore.manualSaveLocation.collectAsStateWithLifecycle(initialValue = null)
    var chosen by remember { mutableStateOf<SaveLocation?>(null) }
    var locationError by remember { mutableStateOf<String?>(null) }
    val location = chosen ?: persisted
    val picker = rememberDirectoryPickerLauncher(onDirectorySelected = { selected ->
        if (gate.isCurrent(permit)) {
            chosen = selected; locationError = null
            if (!host.stateStore.setManualSaveLocation(selected)) locationError = "保存先を設定に記録できませんでした。今回の保存には選んだ場所を使います。"
        }
    }, use = FolderUse.SETTING)
    var saved by remember { mutableStateOf<Pair<SaveLocation, String>?>(null) }
    var shareError by remember { mutableStateOf<String?>(null) }
    val share = rememberCompatShareLauncher()
    if (saved == null) ImageEditorDialog(input, onDismiss, confirmLabel = "保存", onResult = { image ->
        val target = requireNotNull(location) { "保存先を選択してください" }
        val path = saveEditedImage(host.fileSystem, target, image) {
            check(gate.isCurrent(permit)) { "画像編集は無効になりました" }
        }
        saved = target to path
        onSaved()
    },
        // Saving a visible result is the commit. Keep its confirmation independently of editor disposal.
        dismissAfterResult = false,
        exportEnabled = location != null && !requiresVisibleManualSaveDestination(location),
        initialDocument = initialDocument,
        onCommitted = onCommitted,
        destination = {
            locationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (location == null || requiresVisibleManualSaveDestination(location)) "保存先を選択してください" else "選択した保存先の edited_images に保存", modifier = Modifier.weight(1f))
                TextButton(onClick = picker) { Text("保存先") }
            }
        }
    )
    saved?.let { (target, path) ->
        FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss, title = { Text("編集した画像を保存しました") },
            text = { Text(shareError ?: path) }, confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } },
            dismissButton = { TextButton(onClick = { scope.launch {
                try {
                    shareError = when (share.share("", "image/jpeg", host.fileSystem.resolveSavedFile(target, path).getOrThrow())) {
                        ShareOutcome.Started -> null
                        ShareOutcome.Refused -> "このファイルは共有できません"
                        ShareOutcome.NotStarted -> "共有を始められませんでした"
                    }
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { shareError = failure.message ?: "共有できませんでした" }
            } }) { Text("共有") } }) }
    }
}
