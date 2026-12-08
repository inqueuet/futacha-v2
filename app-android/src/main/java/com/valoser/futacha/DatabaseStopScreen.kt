package com.valoser.futacha

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseRestore
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatMigrationProgress

/**
 * 12-S1 (design part 2, 1-4; the owner's decision, chapter 3 item 18 A): shown first, in place of every mode's own
 * screens, when the app's data cannot be opened. The app does not start on an empty database. A minimal screen for
 * now: the reason, where a corrupt file was set aside (or that the file was left as it was), "もう一度試す", and
 * "控えから戻す" (design 1-5): offered when there is a backup (or the copy made before the migration) to restore from;
 * it tells what is lost and acts only when the person confirms. [restoreSource] null: nothing to restore from.
 */
/**
 * Whether MainActivity shows the stop screen in place of every mode's screens: the database stopped, a retry or
 * restore is running, or one ended without opening (P12-20). Gemini 12-07 M-01: the last stays true once the database
 * opens after all, as the process restarts then - the modes' screens were composed for one frame before.
 */
internal fun showsDatabaseStopScreen(status: CompatDatabases.Status, retrying: Boolean, retryFailed: Boolean): Boolean =
    status is CompatDatabases.Status.Stopped || retrying || retryFailed

@Composable
internal fun DatabaseStopScreen(
    status: CompatDatabases.Status.Stopped,
    retrying: Boolean,
    onRetry: () -> Unit,
    restoreSource: CompatDatabaseRestore.Source? = null,
    onRestore: (CompatDatabaseRestore.Source) -> Unit = {},
) {
    var confirming by remember { mutableStateOf<CompatDatabaseRestore.Source?>(null) }
    MaterialTheme {
        DatabaseScreenSystemBars(MaterialTheme.colorScheme.surface)
        Surface(modifier = Modifier.fillMaxSize().testTag(DATABASE_STOP_SCREEN_TAG)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    "アプリのデータを開けません",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    "タブ・履歴・設定などのデータを開けなかったため、ここで止まっています。" +
                        "データを失わないよう、空のデータでは始めません。",
                    style = MaterialTheme.typography.bodyLarge,
                )
                val place = status.setAsidePath
                Text(
                    if (place != null) "壊れていたファイルは消さずに、次の場所へ移しました。\n$place"
                    else "データのファイルは触らずに、そのまま残しています。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(DATABASE_STOP_PLACE_TAG),
                )
                if (status.newerFile) {
                    // A newer app's data: this older app cannot open it, and an older backup must not replace it.
                    Text(
                        "このデータは新しい版のアプリが作った物なので、この版では開けません。新しい版のアプリを入れてください。",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag(DATABASE_STOP_NEWER_TAG),
                    )
                }
                Text("理由：${status.reason}", style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = onRetry,
                    enabled = !retrying,
                    modifier = Modifier.fillMaxWidth().testTag(DATABASE_STOP_RETRY_TAG),
                ) {
                    Text(if (retrying) "確かめています…" else "もう一度試す")
                }
                if (!status.newerFile) OutlinedButton(
                    onClick = { confirming = restoreSource },
                    enabled = !retrying && restoreSource != null,
                    modifier = Modifier.fillMaxWidth().testTag(DATABASE_STOP_RESTORE_TAG),
                ) {
                    Text("控えから戻す")
                }
                if (restoreSource == null && !status.newerFile) {
                    Text(
                        "戻せる控えはまだありません。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag(DATABASE_STOP_NO_BACKUP_TAG),
                    )
                }
            }
        }
        confirming?.let { source ->
            AlertDialog(
                onDismissRequest = { confirming = null },
                title = { Text("控えから戻しますか？") },
                text = { Text(CompatDatabaseRestore.warning(source), modifier = Modifier.testTag(DATABASE_STOP_RESTORE_WARNING_TAG)) },
                confirmButton = {
                    TextButton(
                        onClick = { confirming = null; onRestore(source) },
                        modifier = Modifier.testTag(DATABASE_STOP_RESTORE_CONFIRM_TAG),
                    ) { Text("戻す") }
                },
                dismissButton = { TextButton(onClick = { confirming = null }) { Text("やめる") } },
            )
        }
    }
}

/**
 * 12-S1 (design part 2, 1-4; the owner approved this visible change in every mode): while the move to Room has run
 * longer than 1 s, this is shown in place of the first screen of all four modes - "準備中" and the step. A move that
 * finishes within 1 s shows nothing.
 */
@Composable
internal fun DatabasePreparingScreen(progress: CompatMigrationProgress) {
    MaterialTheme {
        DatabaseScreenSystemBars(MaterialTheme.colorScheme.surface)
        Surface(modifier = Modifier.fillMaxSize().testTag(DATABASE_PREPARING_SCREEN_TAG)) {
            Column(
                modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, androidx.compose.ui.Alignment.CenterVertically),
            ) {
                Text("準備中", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Text(
                    "アプリのデータを新しい形へ移しています。終わるまでそのままお待ちください。",
                    style = MaterialTheme.typography.bodyLarge,
                )
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    "${progress.stepNumber} / ${progress.stepCount}：${progress.step.label}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(DATABASE_PREPARING_STEP_TAG),
                )
            }
        }
    }
}

/**
 * The stop and "準備中" screens draw edge to edge on their own background, so the system bars are made transparent
 * and their icons dark on a light background (light on a dark one), as Android does by default. Without this, the
 * bar style of a mode composed just before (futacha's dark bars, white icons) stays on the light screen. Each mode
 * sets its own bars again when it is composed after these screens.
 */
/** Gemini 12-07 M-02: the stop screen's app lock in the stop screen's own theme, surface and system bars. */
@Composable
internal fun DatabaseStopLockFrame(content: @Composable () -> Unit) {
    // Gemini 12-07 r2 R2-H4: shown only while an app lock is set, so it is kept out of Recents as the app is then.
    com.valoser.futacha.shared.ui.AppLockSnapshotProtectedWhileShown()
    MaterialTheme {
        DatabaseScreenSystemBars(MaterialTheme.colorScheme.surface)
        Surface(modifier = Modifier.fillMaxSize()) { content() }
    }
}

@Composable
@Suppress("DEPRECATION")
private fun DatabaseScreenSystemBars(background: Color) {
    val view = LocalView.current
    val darkIcons = background.luminance() > 0.5f
    SideEffect {
        val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
        window.statusBarColor = Color.Transparent.toArgb()
        window.navigationBarColor = Color.Transparent.toArgb()
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = darkIcons
            isAppearanceLightNavigationBars = darkIcons
        }
    }
}

/** Whether the preparing screen stands in for the first screen now: a move runs and has run 1 s (design 1-4). */
internal fun showsDatabasePreparing(
    status: CompatDatabases.Status,
    progress: CompatMigrationProgress?,
    nowUptimeMillis: Long,
): Boolean = status is CompatDatabases.Status.Opening && progress != null && progress.shouldShow(nowUptimeMillis)

internal const val DATABASE_STOP_SCREEN_TAG = "database-stop-screen"
internal const val DATABASE_STOP_PLACE_TAG = "database-stop-place"
internal const val DATABASE_STOP_RETRY_TAG = "database-stop-retry"
internal const val DATABASE_STOP_RESTORE_TAG = "database-stop-restore"
internal const val DATABASE_STOP_NO_BACKUP_TAG = "database-stop-no-backup"
internal const val DATABASE_STOP_NEWER_TAG = "database-stop-newer"
internal const val DATABASE_STOP_RESTORE_WARNING_TAG = "database-stop-restore-warning"
internal const val DATABASE_STOP_RESTORE_CONFIRM_TAG = "database-stop-restore-confirm"
internal const val DATABASE_PREPARING_SCREEN_TAG = "database-preparing-screen"
internal const val DATABASE_PREPARING_STEP_TAG = "database-preparing-step"
