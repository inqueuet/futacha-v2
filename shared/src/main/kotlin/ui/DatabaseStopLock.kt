package com.valoser.futacha.shared.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.valoser.futacha.shared.state.AppStateStore

/**
 * P12-15 (owner, 2026-12-06): with the app lock on, the stop screen asks for it before "控えから戻す" replaces the data.
 * The password and the fingerprint setting are preferences, readable while the database is stopped; the failed-attempt
 * counter lives in that database, so here it counts in this process only (it still waits after five misses).
 */
@Composable
fun DatabaseStopLockScreen(
    stateStore: AppStateStore,
    passwordHash: String,
    onUnlocked: () -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler(onBack = onCancel)
    CompositionLocalProvider(LocalAppLockStateStore provides stateStore) {
        // Gemini 12-07 M-02: an old-format password is moved to the current one here too, as on the app's own lock.
        FutachaAppLockScreen(
            passwordHash = passwordHash,
            onUnlocked = onUnlocked,
            onMigrateLegacyHash = { password, hash -> val _ = stateStore.migrateAppLockPasswordHash(password, hash) },
        )
    }
}
