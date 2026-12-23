package com.valoser.futacha.shared.service


import com.valoser.futacha.shared.model.SaveProgress
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import android.app.Application
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import kotlin.coroutines.coroutineContext

private val userInitiatedThreadSaveMutex = Mutex()

class ThreadSaveAlreadyRunningException : IllegalStateException(ProtectedThreadSave.AnotherSaveRunning.message)

/**
 * What a protected save did: it ran, with the block's answer, or it did not start because another save runs. A refusal
 * is not a failure, and every caller says what it shows for it: thrown as an exception, the futacha thread save's
 * generic catch showed it as an unexpected error.
 */
sealed interface ProtectedThreadSave<out T> {
    data class Ran<out T>(val answer: T) : ProtectedThreadSave<T>

    data object AnotherSaveRunning : ProtectedThreadSave<Nothing> {
        val message: String get() = "別の保存を実行中です"
    }
}

/**
 * How the save itself ended. A block that returned is not a save that worked: most return their failure as a value, and
 * the notification then said 「保存が完了しました」 for a save that had failed while the app was away.
 */
enum class ProtectedSaveEnd {
    SAVED,
    /** Something was saved and something was not. */
    PARTLY,
    NOT_SAVED;

    companion object {
        fun of(saved: Int, failed: Int): ProtectedSaveEnd = when {
            saved <= 0 -> NOT_SAVED
            failed > 0 -> PARTLY
            else -> SAVED
        }

        fun of(saved: com.valoser.futacha.shared.model.SavedThread): ProtectedSaveEnd = when (saved.status) {
            com.valoser.futacha.shared.model.SaveStatus.COMPLETED -> SAVED
            // A record that was written holds the posts, also when none of the pictures came (FAILED): not "not saved".
            com.valoser.futacha.shared.model.SaveStatus.PARTIAL, com.valoser.futacha.shared.model.SaveStatus.FAILED,
            com.valoser.futacha.shared.model.SaveStatus.DOWNLOADING -> PARTLY
        }
    }
}

/**
 * Runs one user initiated thread save at a time across every screen and mode.
 *
 * Both platform protectors own a single notification/background-task surface.
 * Rejecting a second save avoids replacing the first save's cancellation target
 * after the user navigates to another thread while it is still running.
 *
 * Kept alive by the platform's notification, so it is not on the screen's scope either: one that was stopped untold when
 * the person followed a link to another thread.
 *
 * [ended] says from the answer of [block] how the save ended, for the notification; there is no default, so every save
 * says it. A block that throws did not save.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
suspend fun <T> runProtectedThreadSave(
    title: String,
    progress: StateFlow<SaveProgress?>,
    ended: (T) -> ProtectedSaveEnd,
    block: suspend () -> T
): ProtectedThreadSave<T> = runExclusiveUserThreadSave {
    withThreadSavePlatformProtection(title, progress, ended, block)
}

internal suspend fun <T> runExclusiveUserThreadSave(block: suspend () -> T): ProtectedThreadSave<T> {
    if (!userInitiatedThreadSaveMutex.tryLock()) return ProtectedThreadSave.AnotherSaveRunning
    return try {
        ProtectedThreadSave.Ran(block())
    } finally {
        userInitiatedThreadSaveMutex.unlock()
    }
}

@Volatile // set on the main thread at start, read from the threads that save
internal var threadSaveApplicationContext: Context? = null

fun initializeAndroidThreadSavePlatformProtection(application: Application) {
    threadSaveApplicationContext = application.applicationContext
}

internal data class AndroidProtectedThreadSave(
    val title: String,
    val progress: StateFlow<SaveProgress?>,
    val job: Job
)

internal object AndroidProtectedThreadSaveRegistry {
    private val saves = MutableStateFlow<Map<String, AndroidProtectedThreadSave>>(emptyMap())

    /** The service observes removal to decide when it may stop itself. */
    val sessions: StateFlow<Map<String, AndroidProtectedThreadSave>> = saves.asStateFlow()

    fun register(save: AndroidProtectedThreadSave): String = UUID.randomUUID().toString().also { id ->
        saves.update { it + (id to save) }
    }

    fun get(id: String): AndroidProtectedThreadSave? = saves.value[id]

    fun cancel(id: String) {
        saves.value[id]?.job?.cancel()
    }

    /** Cancels every protected save; returns how many were running. */
    fun cancelAll(reason: String): Int {
        val running = saves.value.values.toList()
        running.forEach { it.job.cancel(CancellationException(reason)) }
        return running.size
    }

    fun remove(id: String) {
        saves.update { it - id }
    }
}

/**
 * Keeps a user initiated page save alive while the app is backgrounded.
 *
 * Android implements this with a foreground service, wake/wifi locks and a
 * cancellable progress notification. iOS uses a finite UIApplication
 * background task. JVM is a no-op used by host tests.
 */
private suspend fun <T> withThreadSavePlatformProtection(
    title: String,
    progress: StateFlow<SaveProgress?>,
    ended: (T) -> ProtectedSaveEnd,
    block: suspend () -> T
): T {
    val context = threadSaveApplicationContext ?: return block()
    val job = coroutineContext[Job] ?: return block()
    val sessionId = AndroidProtectedThreadSaveRegistry.register(
        AndroidProtectedThreadSave(title = title, progress = progress, job = job)
    )
    val startIntent = Intent(context, AndroidThreadSaveForegroundService::class.java).apply {
        action = AndroidThreadSaveForegroundService.ACTION_START
        putExtra(AndroidThreadSaveForegroundService.EXTRA_SESSION_ID, sessionId)
    }
    val protectionStarted = runCatching { context.startForegroundService(startIntent) }
        .onFailure { AndroidProtectedThreadSaveRegistry.remove(sessionId) }
        .isSuccess
    // Null while it runs and when it was cancelled: a cancelled save posts nothing, as the person asked for it.
    var end: ProtectedSaveEnd? = null
    return try {
        block().also { end = ended(it) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // noted and thrown on
        end = ProtectedSaveEnd.NOT_SAVED
        throw failure
    } finally {
        AndroidProtectedThreadSaveRegistry.remove(sessionId)
        // Notification permission can be denied independently from the save itself.
        // A completed file save must never be reported as failed only because the
        // completion notification could not be posted.
        val told = end
        if (protectionStarted && told != null) {
            val _ = runCatching { AndroidThreadSaveForegroundService.notifySaveEnded(context, told) }
        }
        // Do not stopService here: a fast save can finish before the service
        // reached startForeground, and stopping a service that was started with
        // startForegroundService before it goes foreground crashes the app. The
        // service observes the session removal and stops itself once foreground.
    }
}
