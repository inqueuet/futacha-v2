package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/** Where a mode shows a notice whatever screen is up; null where the mode has none (a system toast is shown then). */
internal val LocalAppNotice = staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * The message a screen or a dialog shows about its work. Work a person asked for goes on when they leave ([LastingWork]):
 * its outcome, written into the state of a screen that is gone, was seen by nobody, and a failed request was taken as
 * done. So lasting work calls [tell], which goes to the screen while it stands and to the app's notices after.
 */
@Stable
internal class ScreenMessage(
    /** What the screen shows; the screen's own effects and its close button may set it. */
    val state: MutableState<String?> = mutableStateOf(null),
    private val appNotice: (String) -> Unit,
) {

    @Volatile
    internal var left = false

    /** The work went through: what the screen said of the try before is over. */
    fun clear() {
        state.value = null
    }

    fun tell(message: String) {
        if (left) appNotice(message) else state.value = message
    }
}

@Composable
internal fun rememberScreenMessage(vararg keys: Any?, shown: () -> MutableState<String?> = { mutableStateOf(null) }): ScreenMessage {
    val context = LocalContext.current.applicationContext
    val appNotice = LocalAppNotice.current ?: { text -> android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show() }
    val latestNotice by rememberUpdatedState(appNotice)
    val message = remember(*keys) { ScreenMessage(shown()) { latestNotice(it) } }
    DisposableEffect(message) {
        message.left = false
        onDispose { message.left = true }
    }
    return message
}
