package com.valoser.futacha.shared.util

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import com.valoser.futacha.shared.model.AppIconVariant
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.EmptyCoroutineContext

private const val ANDROID_ICON_MANAGER_TAG = "AndroidAppIconManager"

/** The latest request: set by any caller, read by [iconWork]. */
private val lastRequestedVariant = java.util.concurrent.atomic.AtomicReference<AppIconVariant?>(null)

// A launcher alias change emits a package-changed event. From API 37 the
// system then closes the task that is on screen even with DONT_KILL_APP, so
// selecting an icon in settings closed the app (G-12). A request made from a
// visible Activity is held and applied once the app's tasks are hidden.
// B-3 (c): older versions close the task too when the change disables the alias it was started from (an old icon -
// ミッドナイト, ふたちゃ（仮） - put back to the chosen one on the first start after an update), so every version holds it.
@Volatile
private var deferredVariant: AppIconVariant? = null

@Suppress("UNUSED_PARAMETER")
internal fun shouldDeferLauncherAliasChange(sdkInt: Int, requestedFromActivity: Boolean): Boolean = requestedFromActivity

/**
 * True when a held icon change may be applied as the launcher Activity stops:
 * the stop is not a configuration change and no task of the app is visible
 * any more. A document or photo picker shown in the app's task keeps it
 * visible, so a pending result is never lost, and a root relaunched by a mode
 * switch keeps the new task visible while the old Activity finishes.
 */
internal fun shouldApplyDeferredIconOnStop(
    isChangingConfigurations: Boolean,
    anyAppTaskVisible: Boolean,
    resultsAwaited: Int = 0
): Boolean = !isChangingConfigurations && !anyAppTaskVisible && resultsAwaited == 0 // r2 R2-H5

/**
 * Gemini 12-07 H-06: below API 32 TaskInfo.isVisible does not exist, and every stop counted as "nothing visible", so a
 * picker, SavedHtmlViewerActivity or a mode switch's new root lost its task to the alias change. There the app counts as
 * visible while any of its Activities is started ([processStarted], ProcessLifecycleOwner, which reports the stop late,
 * so the check after DEFERRED_ICON_RECHECK_DELAY_MILLIS is the one that applies) or while an app task has another
 * package's Activity on top (a document or photo picker shown in the app's task, [topActivityPackages]).
 */
internal fun appLooksVisibleBelowApi32(
    processStarted: Boolean,
    topActivityPackages: List<String?>,
    ownPackage: String
): Boolean = processStarted || topActivityPackages.any { it == null || it != ownPackage } // r2 R2-H5: unknown counts as shown

/**
 * Gemini 12-07 r2 R2-H5: the results the launcher Activity still waits for (a picker, a camera, a browser sign-in).
 * One opened in its own task leaves the app's task hidden, and the change would close it under the picker, losing the
 * result: a held change waits for every result to come back.
 */
/*
 * Kept by request code for the process, not counted per Activity: an Activity made again (a rotation, or the system
 * making it again) waits for the same results, so it keeps the codes and restores them from its saved state after the
 * process ended. A code is added once however often it is noted (before 2026-12-15 a count per Activity was dropped
 * at every destroy while the picker still showed).
 */
private val awaitedActivityResults: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

/** A result with [requestCode] is waited for; false when it was already. */
fun noteActivityResultAwaited(requestCode: Int): Boolean = awaitedActivityResults.add(requestCode)

/** The result with [requestCode] came back (or never will). */
fun noteActivityResultReturned(requestCode: Int) { awaitedActivityResults.remove(requestCode) }

/** The codes still waited for, to keep in saved state. */
fun activityResultsAwaitedCodes(): IntArray = awaitedActivityResults.toIntArray()

/** No result is waited for any more: the waiting Activity finished. */
fun forgetActivityResultsAwaited() { awaitedActivityResults.clear() }

internal fun activityResultsAwaited(): Int = awaitedActivityResults.size

fun applyAppIconVariant(
    platformContext: Context?,
    variant: AppIconVariant
) {
    val context = platformContext?.applicationContext ?: return
    if (shouldDeferLauncherAliasChange(Build.VERSION.SDK_INT, platformContext is Activity)) {
        deferredVariant = variant
        return
    }
    request(context, variant, stillHidden = null)
}

/**
 * Queues [variant] on [iconWork] unless it is the request already queued. [stillHidden], for a held change, is checked
 * again on the icon thread right before the write: the app may have come back on screen, or opened a picker, while the
 * change waited in the queue (2026-12-15).
 */
private fun request(context: Context, variant: AppIconVariant, stillHidden: (() -> Boolean)?) {
    if (lastRequestedVariant.getAndSet(variant) == variant) return
    // PackageManager's component-state update can synchronously touch the system package database: never on the
    // caller's thread (not in the first Compose frame), and one change at a time on their own thread, with no lock held
    // (a caller only sets the request above).
    iconWork.dispatch(EmptyCoroutineContext) {
        when (val outcome = applyAppIconVariantNow(context, variant, stillHidden)) {
            LauncherAliasChange.Applied, LauncherAliasChange.Unchanged, null -> Unit
            // Tried again by the next request of the same icon (unless a newer one came meanwhile).
            is LauncherAliasChange.Failed -> {
                Logger.w(ANDROID_ICON_MANAGER_TAG, "Failed to update launcher aliases: ${outcome.reason::class.simpleName}")
                val _ = lastRequestedVariant.compareAndSet(variant, null)
            }
        }
    }
}

/** A test's launcher entries in place of the device's. */
@Volatile internal var launcherComponentsForTest: ((Context) -> LauncherComponents)? = null

/** Waits until every queued icon change ran (a test's). */
internal suspend fun awaitIconWorkForTest() = kotlinx.coroutines.withContext(iconWork) { }

/** The launcher aliases are changed one request at a time, in order, here only. */
private val iconWork = Dispatchers.IO.limitedParallelism(1)

/** Stops after a launcher Activity started again: a recheck posted by an earlier stop then says nothing (2026-12-15). */
private val launcherStarts = java.util.concurrent.atomic.AtomicLong()

/** Called from the launcher Activity's onStart. */
fun noteLauncherActivityStarted() { val _ = launcherStarts.incrementAndGet() }

/**
 * Called from the launcher Activity's onStop. Applies an icon change held by
 * [applyAppIconVariant] once the app is no longer on screen.
 */
fun applyDeferredAppIconVariantOnStop(activity: Activity) {
    if (deferredVariant == null || activity.isChangingConfigurations) return
    if (tryApplyDeferredAppIconVariant(activity)) return
    // The task can still report itself visible while the stop is delivered.
    // Check once more shortly after, unless a launcher Activity started meanwhile (this one, or one made again).
    val starts = launcherStarts.get()
    Handler(Looper.getMainLooper()).postDelayed({
        if (launcherStarts.get() == starts) tryApplyDeferredAppIconVariant(activity)
    }, DEFERRED_ICON_RECHECK_DELAY_MILLIS)
}

private const val DEFERRED_ICON_RECHECK_DELAY_MILLIS = 1_000L

/** Whether no task of the app is visible; a task that cannot be asked counts as visible (2026-12-15: it counted as not). */
private fun appTasksHidden(activity: Activity): Boolean = runCatching {
    val tasks = activity.getSystemService(ActivityManager::class.java)?.appTasks.orEmpty()
    if (Build.VERSION.SDK_INT >= 32) {
        tasks.none { task -> runCatching { task.taskInfo?.isVisible != false }.getOrDefault(true) }
    } else {
        val processStarted = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(Lifecycle.State.STARTED)
        @Suppress("DEPRECATION")
        val tops = tasks.map { task -> runCatching { task.taskInfo?.topActivity?.packageName }.getOrNull() }
        !appLooksVisibleBelowApi32(processStarted, tops, activity.packageName)
    }
}.getOrDefault(false)

private fun tryApplyDeferredAppIconVariant(activity: Activity): Boolean {
    if (deferredVariant == null) return true
    if (!shouldApplyDeferredIconOnStop(activity.isChangingConfigurations, !appTasksHidden(activity), activityResultsAwaited())) {
        return false
    }
    val variant = deferredVariant ?: return true
    deferredVariant = null
    val starts = launcherStarts.get()
    request(activity.applicationContext, variant, stillHidden = {
        launcherStarts.get() == starts && appTasksHidden(activity) && activityResultsAwaited() == 0
    })
    return true
}

/**
 * Applies [variant] if it is still the latest request: null when a newer one replaced it. A held change ([stillHidden])
 * found back on screen is held again, for the next stop. Every failure, of the check, the reads or the writes, comes back
 * as [LauncherAliasChange.Failed]: before 2026-12-15 one outside the write's catch ended the process from the icon thread,
 * and the same request was never tried again.
 */
private fun applyAppIconVariantNow(context: Context, variant: AppIconVariant, stillHidden: (() -> Boolean)?): LauncherAliasChange? {
    if (lastRequestedVariant.get() != variant) return null
    return try {
        if (stillHidden != null && !stillHidden()) {
            val _ = lastRequestedVariant.compareAndSet(variant, null)
            if (deferredVariant == null) deferredVariant = variant
            return null
        }
        val target = when (variant) {
            AppIconVariant.Current -> LauncherAliases.CURRENT
            AppIconVariant.Classic -> LauncherAliases.CLASSIC
            AppIconVariant.Midnight -> LauncherAliases.MIDNIGHT
        }
        LauncherAliases.show(launcherComponentsForTest?.invoke(context) ?: AndroidLauncherComponents(context.packageManager, context.packageName), target)
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // told to the request, never thrown on the icon thread
        LauncherAliasChange.Failed(failure)
    }
}
