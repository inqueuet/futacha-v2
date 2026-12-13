package com.valoser.futacha

import com.valoser.futacha.shared.util.SMALL_STATE_FILE_MAX_BYTES
import com.valoser.futacha.shared.util.readTextWithin
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** Disabled in shipping variants; enabled only in Baseline Profile target variants. */
/** The objects the receiver seeds, from Hilt (10-11). An entry point: a Kotlin receiver cannot call Hilt's onReceive. */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface BenchmarkFixtureEntryPoint {
    fun appStateStore(): com.valoser.futacha.shared.state.AppStateStore
    fun modeSwitchCoordinator(): com.valoser.futacha.compat.AndroidModeSwitchCoordinator
    fun compatibilityStore(): com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
}

class BenchmarkFixtureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SEED_BENCHMARK_FIXTURE) return
        val pendingResult = goAsync()
        Thread {
            // A malformed broadcast must report failure (the benchmark checks
            // result=-1) instead of throwing on this thread and killing the app.
            pendingResult.resultCode = Activity.RESULT_CANCELED
            try {
                // 12-S0 (design 8-1), on FutachaDatabase since 12-S1: builds an in-memory FutachaDatabase in an
                // R8-strict build and returns the report as the broadcast's data (am broadcast prints it). No file.
                if (intent.getBooleanExtra(EXTRA_ROOM_PROBE, false)) {
                    val report = com.valoser.futacha.shared.state.room.compat.runFutachaDatabaseProbe(context)
                    Log.i(TAG, report)
                    pendingResult.resultData = report
                    pendingResult.resultCode = Activity.RESULT_OK
                    return@Thread
                }
                if (intent.getBooleanExtra(EXTRA_RESTORE_LAUNCHER_DEFAULTS, false)) {
                    restoreLauncherDefaults(context)
                    pendingResult.resultCode = Activity.RESULT_OK
                    return@Thread
                }
                val targetProfile = parseBenchmarkFixtureProfile(intent.getStringExtra(EXTRA_PROFILE))
                if (targetProfile == null) {
                    Log.w(TAG, "Ignoring benchmark fixture request with an unknown profile")
                    return@Thread
                }
                val graph = dagger.hilt.android.EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    BenchmarkFixtureEntryPoint::class.java
                )
                writeLargeThreadPostCount(context, intent.getIntExtra(EXTRA_LARGE_THREAD_POSTS, 0))
                writeSecondTutorialThread(context, intent.getBooleanExtra(EXTRA_SECOND_TUTORIAL_THREAD, false))
                runBlocking(Dispatchers.IO) {
                    // A fixture whose boards were not saved would measure the wrong screen: stopped instead.
                    val saved = graph.appStateStore().setBoards(
                        if (intent.getBooleanExtra(EXTRA_WITH_MIX_BOARDS, false)) listOf(TUTORIAL_BOARD) + MIX_BOARDS
                        else listOf(TUTORIAL_BOARD)
                    )
                    check(saved) { "the benchmark boards were not saved" }
                    val _ = graph.modeSwitchCoordinator().switchTo(
                        target = targetProfile,
                        // As the real switch does (MainActivity): the icon chosen in the settings is kept. After
                        // pm clear that is the default icon, as before.
                        preferredFutachaIcon = graph.appStateStore().appIconVariant.first()
                    ).getOrThrow()
                    graph.compatibilityStore().upsertBenchmarkTutorialBoard(TUTORIAL_COMPAT_BOARD)
                }
                pendingResult.resultCode = Activity.RESULT_OK
            } catch (error: Exception) {
                Log.e(TAG, "Failed to seed the benchmark fixture", error)
            } finally {
                pendingResult.finish()
            }
        }.start()
    }

    private fun restoreLauncherDefaults(context: Context) {
        val packageManager = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val settings = LAUNCHER_ALIASES.map { className ->
                PackageManager.ComponentEnabledSetting(
                    ComponentName(context.packageName, className),
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    PackageManager.DONT_KILL_APP
                )
            }
            packageManager.setComponentEnabledSettings(settings)
        } else {
            LAUNCHER_ALIASES.forEach { className ->
                packageManager.setComponentEnabledSetting(
                    ComponentName(context.packageName, className),
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }

    private companion object {
        const val TAG = "BenchmarkFixture"
        const val ACTION_SEED_BENCHMARK_FIXTURE =
            "com.valoser.futacha.action.SEED_BENCHMARK_FIXTURE"
        const val EXTRA_PROFILE = "profile"
        const val EXTRA_WITH_MIX_BOARDS = "withMixBoards"
        const val EXTRA_RESTORE_LAUNCHER_DEFAULTS = "restoreLauncherDefaults"
        const val EXTRA_ROOM_PROBE = "roomProbe"
        const val EXTRA_LARGE_THREAD_POSTS = "largeThreadPosts"
        const val EXTRA_SECOND_TUTORIAL_THREAD = "secondTutorialThread"

        val LAUNCHER_ALIASES = listOf(
            "com.valoser.futacha.MainActivityAliasCurrent",
            "com.valoser.futacha.MainActivityAliasClassic",
            "com.valoser.futacha.MainActivityAliasMidnight",
            "com.valoser.futacha.MainActivityAliasToshiakiCompat"
        )

        val TUTORIAL_BOARD = BoardSummary(
            id = "t",
            name = "チュートリアル＠ふたちゃ",
            category = "チュートリアル",
            url = "https://www.example.com/t/futaba.php",
            description = "チュートリアル",
            pinned = false
        )

        /** Two real boards so the まとめカタログ entry is offered; only read, never written. */
        val MIX_BOARDS = listOf(
            BoardSummary("bench-may", "may", "", "https://may.2chan.net/b/", ""),
            BoardSummary("bench-img", "img", "", "https://img.2chan.net/b/", "")
        )

        val TUTORIAL_COMPAT_BOARD = ClassicBoard(
            key = compatBoardKey("https://img.2chan.net/b/"),
            name = "チュートリアル＠ふたちゃ",
            // Keep navigation URLs valid for the compatibility URL parser while
            // originalUrl selects the checked-in, network-free repository.
            canonicalUrl = "https://img.2chan.net/b/",
            originalUrl = "https://www.example.com/t/futaba.php",
            sortOrder = 0
        )
    }
}

private const val LARGE_THREAD_FILE = "benchmark_large_thread_posts"
private const val SECOND_THREAD_FILE = "benchmark_second_tutorial_thread"

/** As [writeLargeThreadPostCount]: kept across process restarts (the recreation test kills the process). */
private fun writeSecondTutorialThread(context: Context, on: Boolean) {
    val file = java.io.File(context.noBackupFilesDir, SECOND_THREAD_FILE)
    if (on) file.writeText("1") else file.delete()
    com.valoser.futacha.shared.repo.mock.BenchmarkFixtureHooks.secondTutorialThread = on
}

/** Kept across the process restarts the benchmark makes; only this disabled-in-shipping receiver writes it. */
private fun writeLargeThreadPostCount(context: Context, count: Int) {
    val file = java.io.File(context.noBackupFilesDir, LARGE_THREAD_FILE)
    if (count > 0) file.writeText(count.toString()) else file.delete()
    com.valoser.futacha.shared.repo.mock.BenchmarkFixtureHooks.largeThreadPostCount = count
}

/**
 * Called at startup. Only the benchmark builds look for the file (audit 70): it never exists in shipping builds, whose
 * receiver is disabled, so they skip the look-up.
 */
internal fun loadBenchmarkLargeThreadPostCount(context: Context) {
    val file = benchmarkLargeThreadFile(BuildConfig.BENCHMARK_FIXTURE_ENABLED) { context.applicationInfo.dataDir } ?: return
    com.valoser.futacha.shared.repo.mock.BenchmarkFixtureHooks.secondTutorialThread =
        java.io.File(file.parentFile, SECOND_THREAD_FILE).exists()
    if (!file.exists()) return
    com.valoser.futacha.shared.repo.mock.BenchmarkFixtureHooks.largeThreadPostCount =
        runCatching { file.readTextWithin(SMALL_STATE_FILE_MAX_BYTES).trim().toInt() }.getOrDefault(0)
}

/** Missing selects the default profile; an unknown name is rejected instead of throwing. */
internal fun parseBenchmarkFixtureProfile(raw: String?): ExperienceProfile? {
    if (raw == null) return ExperienceProfile.FUTACHA
    return ExperienceProfile.entries.firstOrNull { it.name == raw }
}

/** The benchmark's large-thread file, or null without touching the disk when [enabled] is false (a shipping build). */
internal fun benchmarkLargeThreadFile(enabled: Boolean, dataDir: () -> String): java.io.File? {
    if (!enabled) return null
    // Not noBackupFilesDir: that getter creates the directory, a write on every startup.
    return java.io.File(dataDir(), "no_backup/$LARGE_THREAD_FILE")
}
