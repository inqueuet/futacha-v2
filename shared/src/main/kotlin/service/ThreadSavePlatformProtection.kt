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

class ThreadSaveAlreadyRunningException : IllegalStateException("別の保存を実行中です")

/**
 * Runs one user initiated thread save at a time across every screen and mode.
 *
 * Both platform protectors own a single notification/background-task surface.
 * Rejecting a second save avoids replacing the first save's cancellation target
 * after the user navigates to another thread while it is still running.
 */
suspend fun <T> runProtectedThreadSave(
    title: String,
    progress: StateFlow<SaveProgress?>,
    block: suspend () -> T
): T = runExclusiveUserThreadSave {
    withThreadSavePlatformProtection(title, progress, block)
}

internal suspend fun <T> runExclusiveUserThreadSave(block: suspend () -> T): T {
    if (!userInitiatedThreadSaveMutex.tryLock()) throw ThreadSaveAlreadyRunningException()
    return try {
        block()
    } finally {
        userInitiatedThreadSaveMutex.unlock()
    }
}

@Volatile // set on the main thread at start, read from the threads that save
private var threadSaveApplicationContext: Context? = null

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
suspend fun <T> withThreadSavePlatformProtection(
    title: String,
    progress: StateFlow<SaveProgress?>,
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
    var completed = false
    return try {
        block().also { completed = true }
    } finally {
        AndroidProtectedThreadSaveRegistry.remove(sessionId)
        // Notification permission can be denied independently from the save itself.
        // A completed file save must never be reported as failed only because the
        // completion notification could not be posted.
        if (protectionStarted && completed) {
            val _ = runCatching { AndroidThreadSaveForegroundService.notifySaveDone(context) }
        }
        // Do not stopService here: a fast save can finish before the service
        // reached startForeground, and stopping a service that was started with
        // startForegroundService before it goes foreground crashes the app. The
        // service observes the session removal and stops itself once foreground.
    }
}
