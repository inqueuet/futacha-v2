package com.valoser.futacha.shared.ui.picker

import androidx.compose.runtime.saveable.rememberSaveable


import com.valoser.futacha.shared.util.closeOffTheCallersThread
import com.valoser.futacha.shared.util.keepOpened
import androidx.compose.runtime.Composable
import com.valoser.futacha.shared.media.MediaFeatureGate
import com.valoser.futacha.shared.media.MediaFeaturePermit
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.mode.LocalExperienceProfileUiController
import com.valoser.futacha.shared.mode.isExperienceProfileSessionCurrent
import com.valoser.futacha.shared.mode.ResultLaunch
import com.valoser.futacha.shared.mode.rememberPurposeResultLauncher
import kotlinx.coroutines.*
import okio.source
import com.valoser.futacha.shared.media.analysis.AnalysisModel
import com.valoser.futacha.shared.media.analysis.ModelStore

internal data class ModelImportRequest(val model: AnalysisModel, val store: ModelStore, val gate: MediaFeatureGate, val permit: MediaFeaturePermit)
internal class ModelImportPicker(val launch: (AnalysisModel, MediaFeaturePermit) -> Unit, val cancel: () -> Unit)

/**
 * The platform owns a single selected stream until ModelStore finishes verification or cancellation.
 *
 * The model and the permit are the launch's purpose, kept in saved state: a screen made again while the picker shows
 * still imports the model asked for, and one of an ended process (another gate) or a feature turned off meanwhile
 * imports nothing.
 */
@Composable
internal fun rememberModelImportPicker(
    store: ModelStore,
    gate: MediaFeatureGate,
    onBusy: (Boolean) -> Unit,
    onImported: (AnalysisModel) -> Unit,
    onError: (String) -> Unit,
): ModelImportPicker {
    val context = LocalContext.current
    val controller by rememberUpdatedState(LocalExperienceProfileUiController.current)
    val busy by rememberUpdatedState(onBusy)
    val imported by rememberUpdatedState(onImported)
    val error by rememberUpdatedState(onError)
    val scope = rememberCoroutineScope()
    val currentStore by rememberUpdatedState(store)
    val currentGate by rememberUpdatedState(gate)
    var cancelledPending by rememberSaveable { mutableStateOf(false) }
    var active by remember { mutableStateOf<Job?>(null) }
    val launcher = rememberPurposeResultLauncher(ActivityResultContracts.OpenDocument()) { uri, session, purpose ->
        val request = decodeModelImportPurpose(purpose, currentStore, currentGate)
        if (request == null || uri == null || cancelledPending || !request.gate.isCurrent(request.permit) ||
            !isExperienceProfileSessionCurrent(session, controller)) busy(false)
        else active = scope.launch {
            try {
                // One import at a time, so the caller waits for it to end; a cancel still stops the other app's open and
                // ends the read by closing the stream (OutsideDocuments).
                val _ = com.valoser.futacha.shared.util.outsideWork {
                    request.store.import(request.model, request.permit) {
                        requireNotNull(keepOpened<java.io.InputStream>(::closeOffTheCallersThread) {
                            kotlinx.coroutines.runInterruptible(com.valoser.futacha.shared.util.AppDispatchers.io) {
                                open(context.contentResolver, uri)?.let(::keep)
                            }
                        }) { "モデルファイルを開けません" }.source()
                    }
                }.getOrThrow()
                ensureActive()
                if (request.gate.isCurrent(request.permit) && isExperienceProfileSessionCurrent(session, controller)) imported(request.model)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (request.gate.isCurrent(request.permit) && isExperienceProfileSessionCurrent(session, controller)) error(failure.message ?: "モデルを取り込めませんでした")
            } finally { busy(false) }
        }
    }
    return ModelImportPicker(launch = { model, permit ->
        val launchGate = currentGate
        if (!launcher.waiting && active?.isCompleted != false && launchGate.isCurrent(permit)) {
            cancelledPending = false; busy(true)
            try {
                when (launcher.launch(arrayOf("*/*"), purpose = "${model.name}|${launchGate.encode(permit)}")) {
                    ResultLaunch.STARTED -> Unit
                    ResultLaunch.ALREADY_WAITING -> busy(false)
                }
            } catch (failure: Exception) { busy(false); error(failure.message ?: "モデルを選択できません") }
        }
    }, cancel = { cancelledPending = true; active?.cancel(); if (active?.isCompleted != false) busy(false) })
}

/** The import a picker's [purpose] asked for, while its permit is still current; null otherwise. */
internal fun decodeModelImportPurpose(purpose: String?, store: ModelStore, gate: MediaFeatureGate): ModelImportRequest? {
    val separator = purpose?.indexOf('|')?.takeIf { it > 0 } ?: return null
    val model = AnalysisModel.entries.firstOrNull { it.name == purpose.substring(0, separator) } ?: return null
    val permit = gate.decode(purpose.substring(separator + 1)) ?: return null
    return ModelImportRequest(model, store, gate, permit)
}
