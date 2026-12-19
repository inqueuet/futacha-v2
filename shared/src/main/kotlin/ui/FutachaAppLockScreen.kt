package com.valoser.futacha.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.ui.board.rememberStableTextInputState
import com.valoser.futacha.shared.util.safeEpochElapsedMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Whether the app content is shown, as of the last composition. Use it to hide
 * UI (dialogs, sheets); code that acts on commands or runs in coroutines must
 * read [LocalFutachaAppLockHolder] instead, because Android pauses
 * recomposition after ON_STOP and this value then stays `true` (C-1).
 */
internal val LocalFutachaAppUnlocked = androidx.compose.runtime.staticCompositionLocalOf { true }

@Composable
internal fun FutachaAppLockScreen(
    passwordHash: String,
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * The persisted counter / cool-down (read once per process) and the writer for changes. The
     * counter itself lives in [AppLockAttemptTracker.Process]; without a store it still survives
     * rotation and re-locking but not a force-stop.
     */
    persistedAttempts: AppLockAttemptState = AppLockAttemptState(),
    onAttemptsChanged: (AppLockAttemptState) -> Unit = {},
    /** False while the persisted state is still being read: unlocking is ignored until then. */
    attemptsLoaded: Boolean = true,
    onMigrateLegacyHash: suspend (password: String, verifiedHash: String) -> Unit = { _, _ -> },
    /** The store the device-credential screen writes the new password to (the lock gate is outside the app's providers). */
    deviceCredentialStore: com.valoser.futacha.shared.state.AppStateStore? = null
) {
    // A password a damaged settings file lost: the device's screen lock, then a new password (owner 2026-12-07).
    if (com.valoser.futacha.shared.state.isAppLockDeviceCredentialMarker(passwordHash)) {
        AppLockDeviceCredentialScreen(onUnlocked = onUnlocked, modifier = modifier, stateStore = deviceCredentialStore)
        return
    }
    var input by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    val tracker = AppLockAttemptTracker.Process
    // Bumped whenever the tracker changes or a cool-down ends, so the remaining wait is re-read.
    var attemptRefreshToken by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_VARIABLE")
    val observedRefreshToken = attemptRefreshToken
    val lockoutRemainingMillis = tracker.remainingMillis()
    val isTemporarilyLocked = lockoutRemainingMillis > 0L || !attemptsLoaded
    val currentOnAttemptsChanged by rememberUpdatedState(onAttemptsChanged)
    val lockoutRemainingSeconds = lockoutRemainingMillis / 1_000L + if (lockoutRemainingMillis % 1_000L == 0L) 0L else 1L
    val inputState = rememberStableTextInputState(
        text = input,
        onTextChange = {
            input = it
            isError = false
        }
    )

    LaunchedEffect(attemptsLoaded) {
        if (attemptsLoaded) {
            tracker.restoreOnce(persistedAttempts)
            attemptRefreshToken += 1
        }
    }
    LaunchedEffect(attemptRefreshToken) {
        val delayMillis = tracker.remainingMillis()
        if (delayMillis > 0L) {
            delay(delayMillis)
            // The wait is over: persist that, so a force-stop now does not make the next launch wait again.
            currentOnAttemptsChanged(tracker.snapshot())
            attemptRefreshToken += 1
        }
    }

    val currentOnMigrateLegacyHash by rememberUpdatedState(onMigrateLegacyHash)
    val submitter = remember {
        AppLockPasswordSubmitter(migrateLegacyHash = { password, hash -> currentOnMigrateLegacyHash(password, hash) })
    }
    var isChecking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currentOnUnlocked by rememberUpdatedState(onUnlocked)

    fun submit() {
        if (!attemptsLoaded || isChecking) return
        val attempt = input
        isChecking = true
        scope.launch {
            val outcome = try {
                submitter.submit(attempt, passwordHash, tracker)
            } finally {
                isChecking = false
            }
            when (outcome) {
                AppLockSubmitOutcome.Ignored -> Unit
                AppLockSubmitOutcome.LockedOut -> {
                    isError = true
                }
                AppLockSubmitOutcome.Unlocked -> {
                    input = ""
                    isError = false
                    currentOnAttemptsChanged(tracker.snapshot())
                    currentOnUnlocked()
                }
                is AppLockSubmitOutcome.Failed -> {
                    currentOnAttemptsChanged(tracker.snapshot())
                    attemptRefreshToken += 1
                    isError = true
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp),
            shape = MaterialTheme.shapes.large,
            tonalElevation = 3.dp
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp)
                )
                Text(
                    text = "ふたちゃ",
                    style = MaterialTheme.typography.headlineSmall
                )
                OutlinedTextField(
                    value = inputState.value,
                    onValueChange = { nextValue ->
                        inputState.onValueChange(nextValue)
                    },
                    label = { Text("パスワード") },
                    singleLine = true,
                    enabled = !isChecking,
                    isError = isError,
                    supportingText = if (isError) {
                        {
                            Text(
                                if (isTemporarilyLocked) {
                                    "${lockoutRemainingSeconds}秒後に再試行できます。"
                                } else {
                                    "パスワードが違います。"
                                }
                            )
                        }
                    } else {
                        null
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions.Default.copy(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (input.isNotBlank() && !isTemporarilyLocked && !isChecking) {
                                submit()
                            }
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { submit() },
                    enabled = input.isNotBlank() && !isTemporarilyLocked && !isChecking,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("確認中", modifier = Modifier.padding(start = 8.dp))
                    } else {
                        Text("解除")
                    }
                }
            }
        }
    }
}

internal fun appLockRemainingMillis(lockoutUntilMillis: Long, nowMillis: Long): Long {
    if (lockoutUntilMillis <= nowMillis) return 0L
    return safeEpochElapsedMillis(lockoutUntilMillis, nowMillis)
}

internal fun appLockRemainingSeconds(lockoutUntilMillis: Long, nowMillis: Long): Long {
    val remainingMillis = appLockRemainingMillis(lockoutUntilMillis, nowMillis)
    return remainingMillis / 1_000L + if (remainingMillis % 1_000L == 0L) 0L else 1L
}

@Composable
internal fun FutachaAppLockLoadingScreen(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}

internal enum class FutachaAppLockGate { Loading, Error, Locked, Unlocked }

internal fun resolveFutachaAppLockGate(
    storedHash: String?,
    isUnlockedForSession: Boolean,
    loadingSentinel: String,
    errorSentinel: String
): FutachaAppLockGate = when {
    storedHash == loadingSentinel -> FutachaAppLockGate.Loading
    // Fail closed: an unreadable lock state must not reveal the app.
    storedHash == errorSentinel -> FutachaAppLockGate.Error
    storedHash != null && !isUnlockedForSession -> FutachaAppLockGate.Locked
    else -> FutachaAppLockGate.Unlocked
}

@Composable
internal fun FutachaAppLockGateContent(
    gate: FutachaAppLockGate,
    passwordHash: String,
    onUnlocked: () -> Unit,
    onRetry: () -> Unit,
    persistedAttempts: AppLockAttemptState = AppLockAttemptState(),
    onAttemptsChanged: (AppLockAttemptState) -> Unit = {},
    attemptsLoaded: Boolean = true,
    onMigrateLegacyHash: suspend (password: String, verifiedHash: String) -> Unit = { _, _ -> },
    deviceCredentialStore: com.valoser.futacha.shared.state.AppStateStore? = null
) {
    Box(Modifier.fillMaxSize().appLockSnapshotFrameReady()) {
        when (gate) {
            FutachaAppLockGate.Loading -> FutachaAppLockLoadingScreen()
            FutachaAppLockGate.Error -> FutachaAppLockLoadErrorScreen(onRetry = onRetry)
            FutachaAppLockGate.Locked -> {
                FutachaAppLockScreen(
                    passwordHash = passwordHash,
                    onUnlocked = onUnlocked,
                    persistedAttempts = persistedAttempts,
                    onAttemptsChanged = onAttemptsChanged,
                    attemptsLoaded = attemptsLoaded,
                    onMigrateLegacyHash = onMigrateLegacyHash,
                    deviceCredentialStore = deviceCredentialStore
                )
            }
            FutachaAppLockGate.Unlocked -> Unit
        }
    }
}

/**
 * Covers the still-composed app while it is relocked.  The in-window surface
 * hides the app (and blocks its input) in the same frame the lock engages; the
 * full-screen dialog window is created afterwards, so it is stacked above any
 * dialog, sheet or menu window the app already had open.
 */
@Composable
internal fun FutachaAppLockOverlay(content: @Composable () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {}
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            content()
        }
    }
}

/**
 * Shown instead of an endless loading screen when the shared compatibility data could
 * not be read (M74). Nothing of the app or its lock state is revealed; retry reloads it.
 */
@Composable
internal fun FutachaStoreLoadErrorScreen(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .appLockSnapshotFrameReady()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            )
            Text(
                text = "保存データ（板・履歴・設定）を読み込めませんでした。端末の空き容量を確認してから、再試行してください。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            OutlinedButton(onClick = onRetry) {
                Text("再試行")
            }
        }
    }
}

/**
 * Shown by the Android and Desktop hosts when their start failed (L125: the network services, the stores), with the
 * 再試行 iOS already offered; before, the app could only be closed and opened again. [message] is the failure's.
 */
@Composable
fun FutachaStartupErrorScreen(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            )
            Text(
                text = "アプリを起動できませんでした",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            OutlinedButton(onClick = onRetry) {
                Text("再試行")
            }
        }
    }
}

@Composable
internal fun FutachaAppLockLoadErrorScreen(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            )
            Text(
                text = "起動ロックの設定を読み込めませんでした。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            OutlinedButton(onClick = onRetry) {
                Text("再試行")
            }
        }
    }
}
