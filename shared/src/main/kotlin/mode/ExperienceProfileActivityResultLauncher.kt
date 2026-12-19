@file:MustUseReturnValues

package com.valoser.futacha.shared.mode

import com.valoser.futacha.shared.util.BoundedSavedNullableText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
/** What [ExperienceProfileActivityResultLauncher.launch] did. */
enum class ResultLaunch {
    /** The other app was started; its result comes to the callback once. */
    STARTED,

    /**
     * Not started: this launcher still waits for an earlier result, and one launcher cannot tell two results apart. The
     * earlier one is kept (before 2026-12-15 a second launch replaced it, and a second launch that failed removed it).
     */
    ALREADY_WAITING,
}

/**
 * The only Activity Result launcher used by the shared Android UI.
 *
 * Launch captures the active experience-profile generation. A callback from a picker,
 * permission dialog, or external recognizer is delivered only once and only while that
 * exact profile session is still current. Launch failures clear their token so a later
 * callback cannot consume stale authority.
 *
 * What is waited for lives in saved state, with the launch's purpose: a screen made again while the other app shows
 * (a rotation, the process ended in the background) gets the result and what it was for, so it never keeps that in a
 * plain `remember` (a structural test). The caller records what it asked only after [ResultLaunch.STARTED].
 */
class ExperienceProfileActivityResultLauncher<I> internal constructor(
    private val isWaiting: () -> Boolean,
    private val launchCurrent: (I, String?) -> ResultLaunch,
) {
    /** Whether a result is waited for: a launch now would be refused. */
    val waiting: Boolean get() = isWaiting()

    /** Starts the other app with [input]; [purpose] (bounded saved text) comes back with the result. */
    fun launch(input: I, purpose: String? = null): ResultLaunch = launchCurrent(input, purpose)
}

@Composable
fun <I, O> rememberExperienceProfileActivityResultLauncher(
    contract: ActivityResultContract<I, O>,
    onCurrentResult: (O, ExperienceProfileSessionToken) -> Unit
): ExperienceProfileActivityResultLauncher<I> {
    val callbackState = rememberUpdatedState(onCurrentResult)
    return rememberPurposeResultLauncher(contract) { result, session, _ -> callbackState.value(result, session) }
}

/** As [rememberExperienceProfileActivityResultLauncher], and the callback gets the launch's purpose back. */
@Composable
fun <I, O> rememberPurposeResultLauncher(
    contract: ActivityResultContract<I, O>,
    onCurrentResult: (O, ExperienceProfileSessionToken, purpose: String?) -> Unit
): ExperienceProfileActivityResultLauncher<I> {
    val controllerState = rememberUpdatedState(LocalExperienceProfileUiController.current)
    val callbackState = rememberUpdatedState(onCurrentResult)
    // Saved with the instance state, like the launcher's own registry key: after the
    // process is killed while the picker is open, the restored launcher receives the
    // result and the token must still be there to authorize it (M-4).
    val pendingToken = rememberSaveable(stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    val pendingPurpose = rememberSaveable(stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    val resultGate = remember(pendingToken, pendingPurpose) { SavedExperienceProfileResultGate(pendingToken, pendingPurpose) }
    DisposableEffect(resultGate) { onDispose { resultGate.clear() } }
    val launcher = rememberLauncherForActivityResult(contract) { result ->
        val purpose = resultGate.purpose()
        val session = resultGate.consumeIfCurrent(controllerState.value)
            ?: return@rememberLauncherForActivityResult
        callbackState.value(result, session, purpose)
    }
    return remember(launcher, resultGate) {
        ExperienceProfileActivityResultLauncher(isWaiting = resultGate::waiting) { input, purpose ->
            launchThroughResultGate(resultGate, controllerState.value, purpose) { launcher.launch(input) }
        }
    }
}

/**
 * Marks the launch in [gate] and runs [launch], unless [gate] waits already. A launch that throws leaves no token
 * behind for a later callback, and touches no earlier one.
 */
internal inline fun launchThroughResultGate(
    gate: SavedExperienceProfileResultGate,
    controller: ExperienceProfileUiController,
    purpose: String?,
    launch: () -> Unit,
): ResultLaunch {
    if (!gate.markLaunched(controller, purpose)) return ResultLaunch.ALREADY_WAITING
    try {
        launch()
    } catch (error: Throwable) {
        gate.clear()
        throw error
    }
    return ResultLaunch.STARTED
}

/** Said when the system has no app that can show a picker, or refuses to start it. */
internal const val PICKER_UNAVAILABLE_MESSAGE = "ファイルを選ぶ画面を開けませんでした"

/**
 * Starts a picker with [launch]. When no app can show it ([android.content.ActivityNotFoundException]) or the system
 * refuses ([SecurityException]), [onError] says so and the screen stays as it is, so the user can try again.
 */
internal inline fun launchPickerOrReport(onError: (String) -> Unit, launch: () -> Unit) {
    try {
        launch()
    } catch (_: android.content.ActivityNotFoundException) {
        onError(PICKER_UNAVAILABLE_MESSAGE)
    } catch (_: SecurityException) {
        onError(PICKER_UNAVAILABLE_MESSAGE)
    }
}

/** [ExperienceProfileResultGate] whose pending token and purpose live in saveable state. */
internal class SavedExperienceProfileResultGate(
    private val pending: MutableState<String?>,
    private val pendingPurpose: MutableState<String?> = mutableStateOf(null),
) {
    /** Marks a launch; false (and nothing changed) when one is waited for already. */
    fun markLaunched(controller: ExperienceProfileUiController, purpose: String? = null): Boolean {
        if (pending.value != null) return false
        pending.value = encodeExperienceProfileSessionToken(captureExperienceProfileSession(controller))
        pendingPurpose.value = purpose
        return true
    }

    fun waiting(): Boolean = pending.value != null

    /** The purpose of the launch waited for. */
    fun purpose(): String? = pendingPurpose.value

    fun consumeIfCurrent(controller: ExperienceProfileUiController): ExperienceProfileSessionToken? {
        val token = decodeExperienceProfileSessionToken(pending.value)
        clear()
        return token?.takeIf { isExperienceProfileSessionCurrent(it, controller) }
    }

    fun clear() {
        pending.value = null
        pendingPurpose.value = null
    }
}

internal fun encodeExperienceProfileSessionToken(token: ExperienceProfileSessionToken): String =
    "${token.profile.persistedValue}:${token.generation}"

internal fun decodeExperienceProfileSessionToken(value: String?): ExperienceProfileSessionToken? {
    val separator = value?.lastIndexOf(':')?.takeIf { it > 0 } ?: return null
    val profile = ExperienceProfile.entries.firstOrNull { it.persistedValue == value.substring(0, separator) }
        ?: return null
    val generation = value.substring(separator + 1).toLongOrNull() ?: return null
    return ExperienceProfileSessionToken(profile, generation)
}
