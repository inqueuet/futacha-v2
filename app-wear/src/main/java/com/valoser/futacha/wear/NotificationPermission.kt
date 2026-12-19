package com.valoser.futacha.wear

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.valoser.futacha.shared.util.PreferencesCommit
import com.valoser.futacha.shared.util.commitEdits
import com.valoser.futacha.wear.sync.WatchPreferences
import kotlinx.coroutines.launch

/**
 * What the watch knows of its request for the notification permission (Android 13 and later). The request is made only
 * when the person taps the button beside the reason, never at start (2026-12-15: it was asked before anything said what
 * it is for, and marked as asked before the answer came, so closing the dialog ended the asking for good).
 */
internal enum class NotificationAsk(val stored: String?) {
    NotAsked(null),

    /** Marked by an earlier version before the answer: closed, refused or allowed then is not known. */
    AskedOnce("asked_once"),

    /** Closed without an answer, or not shown at all: it may be asked again, or allowed in the settings. */
    ClosedOrNotShown("closed"),

    /** Refused once: the system shows the request again. */
    Refused("refused"),

    /** Refused again: the system no longer shows the request, so only the settings can allow it. */
    RefusedForGood("refused_for_good"),

    /** Allowed when asked (it can be taken back in the settings later). */
    Allowed("allowed"),
}

/**
 * The state after an answer. Android says only granted or not, and whether it would explain before asking again: a
 * refusal sets that, a closed dialog does not, and a second refusal clears it.
 */
internal fun notificationAskAfter(before: NotificationAsk, granted: Boolean, showRationale: Boolean): NotificationAsk = when {
    granted -> NotificationAsk.Allowed
    showRationale -> NotificationAsk.Refused
    before == NotificationAsk.Refused || before == NotificationAsk.RefusedForGood -> NotificationAsk.RefusedForGood
    else -> NotificationAsk.ClosedOrNotShown
}

internal const val NOTIFICATION_ASK_REASON = "通知を許可すると、監視ワードのお知らせと読み上げ中の表示が出ます"
internal const val NOTIFICATION_ASK_BUTTON = "通知を許可"
internal const val NOTIFICATION_SETTINGS_BUTTON = "設定で通知を許可"

/** What the home screen offers: the reason, and the ways that can still allow notifications. */
internal data class NotificationAskUi(val reason: String, val canAsk: Boolean, val canOpenSettings: Boolean)

/** Null when nothing is to be asked: before Android 13 (no such permission), or allowed now. */
internal fun notificationAskUi(sdkInt: Int, granted: Boolean, ask: NotificationAsk?): NotificationAskUi? {
    if (sdkInt < Build.VERSION_CODES.TIRAMISU || granted || ask == null) return null
    return when (ask) {
        NotificationAsk.NotAsked, NotificationAsk.Refused -> NotificationAskUi(NOTIFICATION_ASK_REASON, canAsk = true, canOpenSettings = false)
        NotificationAsk.AskedOnce, NotificationAsk.ClosedOrNotShown, NotificationAsk.Allowed ->
            NotificationAskUi(NOTIFICATION_ASK_REASON, canAsk = true, canOpenSettings = true)
        NotificationAsk.RefusedForGood -> NotificationAskUi(NOTIFICATION_ASK_REASON, canAsk = false, canOpenSettings = true)
    }
}

/** The stored answer. The earlier version kept only "asked" (true), written before the answer. */
internal object NotificationAskStore {
    const val PREFS_NAME = "futacha_wear_permissions"
    const val KEY_EARLIER_ASKED = "notification_permission_requested"
    const val KEY_ANSWER = "notification_permission_answer"

    fun read(prefs: SharedPreferences): NotificationAsk {
        val stored = prefs.getString(KEY_ANSWER, null)
        return when {
            // A value this version does not know (a later version wrote it): offer both ways.
            stored != null -> NotificationAsk.entries.firstOrNull { it.stored == stored } ?: NotificationAsk.ClosedOrNotShown
            prefs.getBoolean(KEY_EARLIER_ASKED, false) -> NotificationAsk.AskedOnce
            else -> NotificationAsk.NotAsked
        }
    }

    /** False when the disk did not take it; the next start then offers what the earlier answer did. */
    fun write(prefs: SharedPreferences, ask: NotificationAsk): Boolean =
        prefs.commitEdits { if (ask.stored == null) remove(KEY_ANSWER) else putString(KEY_ANSWER, ask.stored) } is
            PreferencesCommit.Written

    suspend fun load(context: Context): NotificationAsk = WatchPreferences.read(context, PREFS_NAME, ::read)

    suspend fun save(context: Context, ask: NotificationAsk): Boolean = WatchPreferences.read(context, PREFS_NAME) { write(it, ask) }
}

/** The home screen's notification request: what to show, and the two actions. */
internal class NotificationAskState(
    val ui: NotificationAskUi?,
    val ask: () -> Unit,
    val openSettings: () -> Unit,
    /** True after "設定を開く" opened neither settings screen: the screen says where to allow it by hand. */
    val settingsNotOpened: Boolean = false,
)

internal const val NOTIFICATION_SETTINGS_NOT_OPENED = "設定を開けませんでした。時計の設定の「アプリ」から、ふたちゃの通知を許可してください"

private fun notificationsGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/**
 * The only place the watch asks for a permission (WearPermissionRequestArchitectureTest). Whether it is allowed is read
 * again on every resume, so allowing or taking it back in the settings shows at once.
 */
@Composable
internal fun rememberNotificationAsk(): NotificationAskState {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(notificationsGranted(context)) }
    var ask by remember { mutableStateOf<NotificationAsk?>(null) }
    LaunchedEffect(Unit) {
        val loaded = NotificationAskStore.load(context)
        if (ask == null) ask = loaded // an answer that came meanwhile is newer
    }
    var settingsNotOpened by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        granted = notificationsGranted(context)
        settingsNotOpened = false
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        granted = notificationsGranted(context)
        val showRationale = activity?.let {
            ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.POST_NOTIFICATIONS)
        } ?: false
        scope.launch {
            val next = notificationAskAfter(ask ?: NotificationAskStore.load(context), isGranted, showRationale)
            ask = next
            // Unsaved, the next start offers what the earlier answer did: the person can still ask or open the settings.
            val _ = NotificationAskStore.save(context, next)
        }
    }
    return NotificationAskState(
        ui = notificationAskUi(Build.VERSION.SDK_INT, granted, ask),
        ask = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) },
        // Nothing opened: the reason and the other button stay, and the screen says where to allow it by hand.
        openSettings = {
            settingsNotOpened = activity?.let { openNotificationSettings(it.packageName, it::startActivity) } != true
        },
        settingsNotOpened = settingsNotOpened,
    )
}

/**
 * The app's notification settings, or its details screen where a watch has no such page or refuses to open it to this
 * app; false when neither opened. Refusing is not having the screen (ActivityNotFoundException) or not being let in
 * (SecurityException); before, a SecurityException ended the tries before the details screen and reached the caller.
 */
internal fun openNotificationSettings(packageName: String, start: (Intent) -> Unit): Boolean {
    val notificationSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))
    return listOf(notificationSettings, appDetails).any { intent ->
        try {
            start(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
