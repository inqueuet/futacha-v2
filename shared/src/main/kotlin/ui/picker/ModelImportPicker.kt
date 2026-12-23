package com.valoser.futacha.shared.ui.picker

import androidx.compose.runtime.saveable.rememberSaveable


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
import com.valoser.futacha.shared.media.analysis.AnalysisModel
import com.valoser.futacha.shared.media.analysis.ModelStore

internal data class ModelImportRequest(val model: AnalysisModel, val store: ModelStore, val gate: MediaFeatureGate, val permit: MediaFeaturePermit)
internal class ModelImportPicker(val launch: (AnalysisModel, MediaFeaturePermit) -> Unit, val cancel: () -> Unit)

/**
 * One import at a time: another file can be picked once it ended or was stopped. The file is read on a worker the import
 * does not wait for (outsideRead), so stopping it ends it at once also while the other app does not answer.
 *
 * The model and the permit are the launch's purpose, kept in saved state: a screen made again while the picker shows
 * still imports the model asked for; one of an ended process (another gate) or a feature turned off meanwhile imports
 * nothing, and the former is told.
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
    val current = remember(scope) { PickedImport(scope) { busy(it) } }
    val currentStore by rememberUpdatedState(store)
    val currentGate by rememberUpdatedState(gate)
    var cancelledPending by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberPurposeResultLauncher(ActivityResultContracts.OpenDocument()) { uri, session, purpose ->
        val request = decodeModelImportPurpose(purpose, currentStore, currentGate)
        // A file chosen for a request of a process that ended: told, or the person waits for an import that never runs.
        if (request == null && uri != null && !cancelledPending) error(POST_FORM_PICK_LOST)
        if (request == null || uri == null || cancelledPending || !request.gate.isCurrent(request.permit) ||
            !isExperienceProfileSessionCurrent(session, controller)) busy(false)
        else current.start {
            try {
                val _ = com.valoser.futacha.shared.util.outsideRead({ open(context.contentResolver, uri) }) { document ->
                    request.store.import(request.model, request.permit, document)
                }.getOrThrow()
                currentCoroutineContext().ensureActive()
                if (request.gate.isCurrent(request.permit) && isExperienceProfileSessionCurrent(session, controller)) imported(request.model)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (request.gate.isCurrent(request.permit) && isExperienceProfileSessionCurrent(session, controller)) error(failure.message ?: "モデルを取り込めませんでした")
            }
        }
    }
    return ModelImportPicker(launch = { model, permit ->
        val launchGate = currentGate
        if (!launcher.waiting && !current.isRunning && launchGate.isCurrent(permit)) {
            cancelledPending = false; busy(true)
            try {
                when (launcher.launch(arrayOf("*/*"), purpose = "${model.name}|${launchGate.encode(permit)}")) {
                    ResultLaunch.STARTED -> Unit
                    ResultLaunch.ALREADY_WAITING -> busy(false)
                }
            } catch (failure: Exception) { busy(false); error(failure.message ?: "モデルを選択できません") }
        }
    }, cancel = { cancelledPending = true; current.cancel() })
}

/** The import a picker's [purpose] asked for, while its permit is still current; null otherwise. */
internal fun decodeModelImportPurpose(purpose: String?, store: ModelStore, gate: MediaFeatureGate): ModelImportRequest? {
    val separator = purpose?.indexOf('|')?.takeIf { it > 0 } ?: return null
    val model = AnalysisModel.entries.firstOrNull { it.name == purpose.substring(0, separator) } ?: return null
    val permit = gate.decode(purpose.substring(separator + 1)) ?: return null
    return ModelImportRequest(model, store, gate, permit)
}
