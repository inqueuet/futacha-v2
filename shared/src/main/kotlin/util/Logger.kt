@file:kotlin.OptIn(kotlin.ExperimentalMultiplatform::class)

package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.util.lowerHex
import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import java.io.File
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The in-memory state of the persistent log only: never held over the disk (the main thread takes it at start). */
private val persistentLogLock = Any()

/**
 * Takes turns among this process's writers of the log (the log thread and a crash's handler): the file lock below is
 * per process, and a second lock of it in the same process would throw. Taken only on those writing paths.
 */
private val persistentLogWriteLock = Any()
@Volatile private var persistentLogContext: Context? = null
@Volatile private var persistentLogDebuggable = false
@Volatile private var persistentLogFile: File? = null
@Volatile private var persistentLogcatStarted = false
private val loggerLogcatEchoes = LogcatEchoFilter()
private val persistentLogExecutor = ThreadPoolExecutor(
    1,
    1,
    0L,
    TimeUnit.MILLISECONDS,
    ArrayBlockingQueue(2_048),
    { task -> Thread(task, "futacha-persistent-log").apply { isDaemon = true } },
    ThreadPoolExecutor.DiscardOldestPolicy()
)

/**
 * Enables the persistent log. Only in-memory state is set here; resolving the
 * storage directory, rotating the file and starting the logcat capture run on
 * the log thread (G-11), in order before any record queued after this call,
 * so early records are kept.
 */
fun initializeAndroidPersistentLogging(context: Context) {
    val appContext = context.applicationContext ?: context
    persistentLogDebuggable = appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    synchronized(persistentLogLock) {
        persistentLogContext = appContext
        persistentLogFile = null
    }
    // Phase 14 11-D4: from API 30 a crash's stack trace is written as it happens (no logcat child follows the process).
    if (android.os.Build.VERSION.SDK_INT >= 30) installCrashRecorder()
    persistentLogExecutor.execute { loggingNeverFails { val _ = resolvePersistentLogFile() } }
}

@Volatile private var crashRecorderInstalled = false

/** Tests: the persistent log off again, and the crash recorder taken back off the default handler it wrapped. */
internal fun stopPersistentLoggingForTest(handlerBefore: Thread.UncaughtExceptionHandler?) {
    synchronized(persistentLogLock) {
        persistentLogContext = null
        persistentLogFile = null
        crashRecorderInstalled = false
    }
    Thread.setDefaultUncaughtExceptionHandler(handlerBefore)
}

/**
 * Writes an uncaught exception to the persistent log before the previous handler (Crashlytics, then the system's,
 * which ends the process) runs. The write is synchronous: the process does not outlive the handler.
 */
private fun installCrashRecorder() {
    synchronized(persistentLogLock) {
        if (crashRecorderInstalled) return
        crashRecorderInstalled = true
    }
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        val _ = runCatching {
            appendPersistentLogNow("CRASH", "Android", uncaughtExceptionLogText(thread.name, Log.getStackTraceString(error)), lineByLine = true)
        }
        if (previous != null) {
            previous.uncaughtException(thread, error)
        } else {
            android.os.Process.killProcess(android.os.Process.myPid())
            kotlin.system.exitProcess(10)
        }
    }
}

/**
 * Runs on the log thread. Debuggable builds keep the developer-retrievable
 * external files location; release builds store the log in app-private
 * no-backup storage, which other apps cannot read on API 26-29 (S-4), and
 * remove the log an older version left in external storage.
 */
private fun resolvePersistentLogFile(): File? {
    persistentLogFile?.let { return it }
    val context = persistentLogContext ?: return null
    return synchronized(persistentLogWriteLock) {
        persistentLogFile ?: runCatching {
            val debuggable = persistentLogDebuggable
            val directory = if (debuggable) {
                context.getExternalFilesDir(null) ?: context.filesDir
            } else {
                context.noBackupFilesDir
            }
            if (!debuggable) {
                context.getExternalFilesDir(null)
                    ?.let { File(it, PERSISTENT_ERROR_LOG_FILE_NAME) }
                    ?.delete() // false when there is none: nothing to look up first
            }
            File(directory, PERSISTENT_ERROR_LOG_FILE_NAME).also { file ->
                withSharedLogFileLock(file) { if (shouldResetPersistentLog(file.length())) file.delete() }
                persistentLogFile = file
                if (!persistentLogcatStarted) {
                    persistentLogcatStarted = true
                    if (android.os.Build.VERSION.SDK_INT >= 30) startExitReasonCapture(context) else startErrorLogcatCapture(context)
                }
            }
        }.getOrNull()
    }
}

/** Extracts the tag of a `-v time` logcat line ("MM-DD HH:MM:SS.mmm E/Tag( pid): message"). */
internal fun logcatLineTag(line: String): String? {
    val levelIndex = line.indexOf(" E/")
    if (levelIndex < 0) return null
    val start = levelIndex + 3
    val end = line.indexOf('(', start).takeIf { it > start } ?: return null
    return line.substring(start, end).trim().takeIf { it.isNotEmpty() }
}

private fun startErrorLogcatCapture(context: Context) {
    Thread({
        val _ = runCatching {
            // Recover this UID's preceding crash before following the live process.
            val retained = readRetainedCrashLog(android.os.Process.myUid(), ::runLogcatCommand)
            if (retained.isNotBlank()) persistUnseenRetainedCrash(context, retained)
            // The crash buffer is left out: a crash of this process is read
            // from it on the next start, so following it here stored it twice.
            val process = Runtime.getRuntime().exec(
                arrayOf(
                    "logcat", "-b", "main", "-b", "system", "-v", "time", "-T", "1",
                    "--pid=${android.os.Process.myPid()}", "*:E"
                )
            )
            // Nothing reads logcat's stderr otherwise; a full pipe would stop the child.
            Thread({ val _ = runCatching { process.errorStream.use { err -> val buf = ByteArray(512); while (err.read(buf) >= 0) { } } } }, "futacha-logcat-stderr")
                .apply { isDaemon = true; start() }
            try {
                BufferedReader(InputStreamReader(process.inputStream), 1_024).useLines { lines ->
                    lines.forEach { line ->
                        if (!loggerLogcatEchoes.consumeIfEcho(line)) {
                            appendPersistentLog("LOGCAT", "Android", line)
                        }
                    }
                }
            } finally {
                // The child is ended with the reader (it outlived a failed read before).
                process.destroy()
            }
        }
        synchronized(persistentLogLock) { persistentLogcatStarted = false }
    }, "futacha-error-logcat").apply {
        isDaemon = true
        start()
    }
}

/**
 * Phase 14 11-D4 (API 30+): records why this process's previous run ended, once. A marker per process holds the
 * newest exit already looked at; the first start with this code looks back a day.
 */
@androidx.annotation.RequiresApi(30)
private fun startExitReasonCapture(context: Context) {
    Thread({
        val _ = runCatching {
            val processName = android.app.Application.getProcessName()
            val activityManager = context.getSystemService(android.app.ActivityManager::class.java) ?: return@runCatching
            val records = activityManager.getHistoricalProcessExitReasons(context.packageName, 0, 16).map { info ->
                ExitReasonRecord(
                    timestamp = info.timestamp,
                    reason = info.reason,
                    status = info.status,
                    importance = info.importance,
                    processName = info.processName,
                    description = info.description,
                    trace = {
                        runCatching { info.traceInputStream?.bufferedReader()?.use { reader ->
                            reader.lineSequence().take(EXIT_TRACE_MAX_LINES).joinToString("\n")
                        } }.getOrNull()
                    }
                )
            }
            val marker = File(context.noBackupFilesDir, exitMarkerFileName(processName))
            val lastSeen = marker.takeIf { it.exists() }?.let { runCatching { it.readTextWithin(SMALL_STATE_FILE_MAX_BYTES) }.getOrNull() }?.trim()?.toLongOrNull()
                ?: (System.currentTimeMillis() - EXIT_FIRST_LOOK_BACK_MILLIS)
            val (text, newest) = exitReasonLogText(records, processName, lastSeen)
            if (text.isEmpty() || appendPersistentLogNow("EXIT", "Android", text, lineByLine = true)) {
                if (newest > lastSeen) marker.writeText(newest.toString())
            }
        }
    }, "futacha-exit-reasons").apply {
        isDaemon = true
        start()
    }
}

/**
 * Stores only the crash records not stored before. The main and `:ai`
 * processes both read the same UID crash buffer, so the check and the append
 * run under a file lock shared by the processes (F-7).
 */
private fun persistUnseenRetainedCrash(context: Context, retained: String) {
    val directory = context.noBackupFilesDir
    val markerFile = File(directory, CRASH_CAPTURE_MARKER_FILE_NAME)
    RandomAccessFile(File(directory, CRASH_CAPTURE_LOCK_FILE_NAME), "rw").use { lockFile ->
        val lock = lockFile.channel.lock()
        try {
            val lastStored = markerFile.takeIf { it.exists() }?.let { runCatching { it.readTextWithin(SMALL_STATE_FILE_MAX_BYTES) }.getOrNull() }?.takeIf { it.isNotBlank() }
                ?: legacyStoredCrashLine(context, retained)
            val unseen = unseenRetainedCrashLines(retained, lastStored)
            if (unseen.isEmpty() || appendPersistentLogNow("CRASH", "Android", unseen, lineByLine = true)) {
                retained.lines().lastOrNull { it.isNotBlank() }?.let { markerFile.writeText(it) }
            }
        } finally {
            lock.release()
        }
    }
}

/** Versions before the marker file stored a digest of the whole buffer. */
private fun legacyStoredCrashLine(context: Context, retained: String): String? {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(retained.toByteArray()).lowerHex()
    val prefs = context.getSharedPreferences("persistent_crash_capture", Context.MODE_PRIVATE)
    return if (prefs.getString("last_digest", null) == digest) {
        retained.lines().lastOrNull { it.isNotBlank() }
    } else {
        null
    }
}

private const val CRASH_CAPTURE_MARKER_FILE_NAME = "persistent_crash_capture_last_line"
private const val CRASH_CAPTURE_LOCK_FILE_NAME = "persistent_crash_capture.lock"

internal class LogcatRun(val exitCode: Int, val output: String)

/**
 * Reads the crash buffer, falling back to the unfiltered command when `--uid`
 * is rejected (G17): older logcat versions do not know the option and print
 * only an error. Without READ_LOGS logd returns only this app's own UID, which
 * is what `--uid` selected, so the fallback reads the same records.
 */
internal fun readRetainedCrashLog(uid: Int, run: (List<String>) -> LogcatRun?): String {
    val base = listOf("logcat", "-b", "crash", "-d", "-v", "time", "-t", "500")
    run(base + "--uid=$uid" + "*:E")?.takeIf(::isAcceptedLogcatRun)?.let { return it.output }
    return run(base + "*:E")?.takeIf(::isAcceptedLogcatRun)?.output.orEmpty()
}

private fun isAcceptedLogcatRun(run: LogcatRun): Boolean =
    run.exitCode == 0 &&
        !run.output.trimStart().startsWith("Usage:") &&
        !run.output.contains("nrecognized option", ignoreCase = true)

private fun runLogcatCommand(command: List<String>): LogcatRun? = runCommandWithDeadline(
    // Standard error is not read: unread, it could fill its pipe and stop the command (audit 96).
    start = { ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.to(java.io.File("/dev/null"))).start() },
    timeoutMillis = LOGCAT_TIMEOUT_MILLIS,
    maxLines = 500
)

/**
 * Runs a command and returns its exit code and first [maxLines] lines, or null when it fails to start or does not
 * finish within [timeoutMillis] of starting (audit 96: the 5 s covered only the wait for the exit, after the whole
 * output had been read, so a command that stopped printing held the thread for good). The output is read on its own
 * thread; at the deadline the command is ended, which also ends that read.
 */
internal fun runCommandWithDeadline(start: () -> Process, timeoutMillis: Long, maxLines: Int): LogcatRun? {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    val process = runCatching(start).getOrNull() ?: return null
    try {
        val lines = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val reader = Thread({
            val _ = runCatching {
                BufferedReader(InputStreamReader(process.inputStream)).use { input ->
                    // Read to the end so the command never blocks on a full pipe after the kept lines.
                    val kept = ArrayList<String>()
                    input.lineSequence().forEach { if (kept.size < maxLines) kept += it }
                    lines.set(kept.joinToString("\n"))
                }
            }
        }, "LogcatOutput")
        reader.isDaemon = true
        reader.start()
        fun remainingMillis() = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(0)
        // join(0) waits for ever: when starting the command already used the time up, nothing is waited for
        // (Phase 11 audit; the finally below ends the command, which also ends the reader).
        val wait = remainingMillis()
        if (wait <= 0L) return null
        reader.join(wait)
        if (reader.isAlive || !process.waitFor(remainingMillis(), TimeUnit.MILLISECONDS)) return null
        val output = lines.get() ?: return null
        return LogcatRun(process.exitValue(), output)
    } finally {
        if (runCatching { process.exitValue() }.isFailure) process.destroyForcibly()
        val _ = runCatching { process.inputStream.close() }
    }
}

private const val LOGCAT_TIMEOUT_MILLIS = 5_000L

internal fun appendPersistentLog(level: String, tag: String, message: String, throwable: Throwable? = null) {
    if (persistentLogContext == null) return
    if (!shouldPersistAndroidLogLevel(level, persistentLogDebuggable)) return
    persistentLogExecutor.execute { loggingNeverFails { val _ = appendPersistentLogNow(level, tag, message, throwable) } }
}

/**
 * Runs a piece of logging. A log line is never worth the app: whatever goes wrong while one is made or written (a
 * pattern this Android cannot read, a class whose set-up failed once and is missing from then on, a failure whose own
 * text throws) loses that line and nothing else. The handlers of failed work log through [Logger] too, and an
 * exception out of such a handler ends the process, on Android 9 in place of the harmless failure it was told of.
 */
internal inline fun loggingNeverFails(write: () -> Unit) {
    try {
        write()
    } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // an Error of a log line too, see above
        // Straight to logcat with the kind only: the way through this file is what has just failed.
        val _ = runCatching { Log.e("Logger", "A log line was lost: ${failure.javaClass.name}") }
    }
}

/** The record [appendPersistentLogNow] appends: the line(s), then the stack trace; what parsers quote of their input cut. */
internal fun persistentLogText(level: String, tag: String, message: String, throwable: Throwable?, lineByLine: Boolean = false): String =
    censorQuotedInput(
        (if (lineByLine) formatPersistentLogLines(level, tag, message) else formatPersistentLogLine(level, tag, message)) +
            (throwable?.stackTraceToString()?.plus("\n") ?: "")
    )

private fun appendPersistentLogNow(
    level: String,
    tag: String,
    message: String,
    throwable: Throwable? = null,
    /** Keep [message]'s lines as lines (a crash's stack trace), still in one append. */
    lineByLine: Boolean = false
): Boolean {
    val file = resolvePersistentLogFile() ?: return false
    val text = persistentLogText(level, tag, message, throwable, lineByLine)
    return synchronized(persistentLogWriteLock) {
        runCatching { appendRotatingLog(file, if (persistentLogDebuggable) text else redactLogUrls(text)) }.isSuccess
    }
}

/**
 * Appends [text] to [file], first starting it again when it is over its size, all under the file lock the app's
 * processes share (the main one and `:ai` write the same log). With only a lock of its own process, both could find the
 * log too big and delete it, the second deleting the first one's fresh lines, or append to a log the other had just
 * deleted. Called with [persistentLogWriteLock] held.
 */
internal fun appendRotatingLog(file: File, text: String, maxBytes: Long = PERSISTENT_ERROR_LOG_MAX_BYTES) {
    file.parentFile?.mkdirs()
    withSharedLogFileLock(file) {
        if (file.length() > maxBytes) file.delete()
        file.appendText(text)
    }
}

/** Runs [block] holding the lock every process of the app takes on [file]'s lock file (blocking until it is free). */
internal fun <T> withSharedLogFileLock(file: File, block: () -> T): T =
    file.parentFile.also { it?.mkdirs() }.let { RandomAccessFile(File(file.parentFile, file.name + PERSISTENT_LOG_LOCK_SUFFIX), "rw").use { lockFile ->
        lockFile.channel.lock().use { block() }
    } }

internal const val PERSISTENT_LOG_LOCK_SUFFIX = ".lock"

/**
 * Cross-platform logging utility
 * Provides a consistent logging interface across Android and iOS platforms
 *
 * FIX: ロギングのベストプラクティス
 *
 * ## ログレベルの使い分け：
 * - d (Debug): 開発時のデバッグ情報（本番では無効化）
 *   例: データフロー、状態遷移、詳細なパラメータ
 *
 * - i (Info): 重要なビジネスイベント（本番でも有効）
 *   例: ユーザーアクション、重要な状態変更、処理完了
 *
 * - w (Warning): 問題が発生したが処理は継続（要注意）
 *   例: リトライ実行、フォールバック使用、想定外の値
 *
 * - e (Error): エラーが発生し処理が失敗（要対応）
 *   例: 例外キャッチ、処理中断、データ不整合
 *
 * ## セキュリティとプライバシー：
 * - 個人情報（メールアドレス、パスワードなど）をログに出力しない
 * - APIキー、トークンなどの機密情報をログに出力しない
 * - ユーザーIDは必要最小限に（できればハッシュ化）
 * - 本番環境ではDebugログを無効化
 *
 * ## パフォーマンス：
 * - 文字列結合は遅延評価を推奨（ラムダ式）
 * - 大量のログ出力はパフォーマンスに影響
 * - ループ内での頻繁なログは避ける
 * - Debug ログは条件付きで出力
 *
 * ## 例外処理：
 * - エラーログには必ず例外オブジェクトを含める
 * - スタックトレースで原因特定を容易に
 * - CancellationExceptionはログ不要（正常なキャンセル）
 */
object Logger {
    fun d(tag: String, message: String) = loggingNeverFails {
        val said = censorQuotedInput(message)
        androidLogcatMessage("DEBUG", said, persistentLogDebuggable)?.let { Log.d(tag, it) }
        appendPersistentLog("DEBUG", tag, said)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) = loggingNeverFails {
        val said = censorQuotedInput(message)
        val printed = androidLogcatMessage("ERROR", said, persistentLogDebuggable) ?: said
        // Same text Log.e(tag, message, throwable) prints, with the stack trace's URLs cut in release.
        val text = androidLogcatErrorText(
            printed,
            // Null where android.util.Log is the stub that answers defaults (plain JVM tests).
            throwable?.let { failure -> Log.getStackTraceString(failure)?.let(::censorQuotedInput) },
            persistentLogDebuggable
        )
        // One logcat entry each, below logd's size limit, so a long trace is not cut (Log.e with a throwable splits too).
        for (entry in androidLogcatEntries(text)) {
            if (persistentLogContext != null && android.os.Build.VERSION.SDK_INT < 30) {
                // android.util.Log prints exactly this text. Expect it before
                // printing so the logcat capture cannot see the copy first.
                loggerLogcatEchoes.expect(tag, entry)
            }
            Log.e(tag, entry)
        }
        appendPersistentLog("ERROR", tag, said, throwable)
    }

    fun w(tag: String, message: String) = loggingNeverFails {
        val said = censorQuotedInput(message)
        androidLogcatMessage("WARN", said, persistentLogDebuggable)?.let { Log.w(tag, it) }
        appendPersistentLog("WARN", tag, said)
    }

    fun i(tag: String, message: String) = loggingNeverFails {
        val said = censorQuotedInput(message)
        androidLogcatMessage("INFO", said, persistentLogDebuggable)?.let { Log.i(tag, it) }
        appendPersistentLog("INFO", tag, said)
    }

    /**
     * A failure on a path that holds secrets (cookies, keys, the app lock): only [operation], a fixed name, and the kind
     * of [failure] are logged, never its message, its causes or its stack, which may quote what was being read
     * (SecretLogArchitectureTest keeps those paths to this).
     */
    fun secretFailure(tag: String, operation: String, failure: Throwable, warning: Boolean = false) {
        val said = "$operation failed (${failure::class.simpleName ?: "unknown"})"
        if (warning) w(tag, said) else e(tag, said)
    }
}
