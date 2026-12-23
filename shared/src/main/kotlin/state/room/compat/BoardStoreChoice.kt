package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import android.content.pm.ApplicationInfo
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.AppStateBoardRoute
import com.valoser.futacha.shared.state.AppStateBoardStore
import com.valoser.futacha.shared.state.PlatformStateStorage
import com.valoser.futacha.shared.util.AnswerNotGivenException
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.launchAnswering
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §4): which store keeps the AppState board list in this process, decided once
 * after the user's database opened, outside every lock (N1), with three outcomes (S6R-C1):
 *
 * - on Room with the import's mark, or the import done now ([AppBoardsImporter]): the table ([RoomBoardStore]);
 * - the file at 14 for this start, or the import failed (its mark checked absent in the same transaction): today's
 *   DataStore and today's sync;
 * - anything else (the database failed this time, the store's load failed): [AppStateBoardRoute.Unavailable], never
 *   the DataStore path (NEW-1). Told once, chosen again at the next start.
 *
 * The import runs after the store's own initialization (its `repairCanonicalBoards`, Gemini S6-M3 (4)) and before
 * any board pass of this process.
 */
internal object BoardStoreChoice {
    private const val TAG = "BoardStoreChoice"

    /** Tests: replaces the importer's checkpoint. */
    @Volatile internal var checkpointForTest: (AppBoardsImporter.Point) -> Unit = {}

    suspend fun choose(
        app: Context,
        compat: AndroidCompatibilityStore,
        storage: PlatformStateStorage,
        databaseName: String = CompatDatabases.DEFAULT_NAME,
    ): AppStateBoardRoute {
        // S6R-H5: "もう一度試す" / "控えから戻す" on the stop screen make a new entry; awaitOpen looks at the current one
        // each time, so nothing taken before the stop is waited for.
        // A file that failed to open is tried again at growing waits (each try opens and reads it anew; every second for
        // ever, before), up to [OPEN_WAIT_MAX_MILLIS]; a new attempt started meanwhile (the stop screen) is seen at once.
        var wait = firstOpenWaitMillis
        while (!CompatDatabases.awaitOpen(app, databaseName)) {
            val status = CompatDatabases.status(app, databaseName)
            withTimeoutOrNull(wait) {
                status.first { it is CompatDatabases.Status.Open || it is CompatDatabases.Status.Opening }
            }
            wait = (wait * 2).coerceAtMost(OPEN_WAIT_MAX_MILLIS)
        }
        return try {
            // Once per store (audit 2026-12-08 S04-01): initialize() ran the repairs and the full re-read again each time.
            compat.ensureInitialized()
            val outcome = AppBoardsImporter(compat, AppBoardsSource.of(app, storage), checkpointForTest).run()
            if (outcome.onTable) {
                Logger.i(TAG, "The AppState boards are on compat_board: $outcome")
                AppStateBoardRoute.Table(RoomBoardStore(compat))
            } else {
                Logger.i(TAG, "The AppState boards stay in DataStore this start: $outcome")
                AppStateBoardRoute.DataStore
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Logger.e(TAG, "Where the boards are could not be decided; no board list this start", failure)
            AppStateBoardRoute.Unavailable(failure)
        }
    }

    /** The first wait after a failed open; tests make it short. */
    @Volatile internal var firstOpenWaitMillis = 1_000L
    private const val OPEN_WAIT_MAX_MILLIS = 60_000L
}

/**
 * 12-S6 (design §4): the AppState store's board store with the app's context. Waits for the choice only: it never
 * chooses on its own nor again. Not started within 10 s in a debuggable build (a test that made the store itself and
 * did not start it), a read fails instead of waiting for ever.
 */
internal class RoutedBoardStore(
    private val app: Context,
    private val storage: PlatformStateStorage,
    private val compat: () -> AndroidCompatibilityStore,
    private val databaseName: String = CompatDatabases.DEFAULT_NAME,
) : AppStateBoardStore {
    private val decided = CompletableDeferred<AppStateBoardRoute>()
    private val started = AtomicBoolean(false)

    override fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        // Answered however it ends: a store that cannot be made is no board list this start, as a failed choice is;
        // a cancelled start (the store closed) is told to the waiters instead of keeping them for ever.
        val _ = scope.launchAnswering(decided) {
            val store = try {
                compat()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // any failure: no board list this start
                Logger.e("RoutedBoardStore", "The compatibility store could not be made; no board list this start", failure)
                return@launchAnswering AppStateBoardRoute.Unavailable(failure)
            }
            BoardStoreChoice.choose(app, store, storage, databaseName)
        }
    }

    override suspend fun route(): AppStateBoardRoute {
        if (!started.get() && (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            withTimeoutOrNull(UNSTARTED_LIMIT_MILLIS) { decidedRoute() }?.let { return it }
            check(started.get()) { "The board store's choice was not started (BoardStoreChoice: call AppStateStore.startBoardStoreChoice)" }
        }
        return decidedRoute()
    }

    /** The choice, or no board list when its start ended without one. */
    private suspend fun decidedRoute(): AppStateBoardRoute = try {
        decided.await()
    } catch (notGiven: AnswerNotGivenException) {
        AppStateBoardRoute.Unavailable(notGiven)
    }

    private companion object {
        const val UNSTARTED_LIMIT_MILLIS = 10_000L
    }
}
