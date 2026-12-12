package com.valoser.futacha.shared.util

/**
 * Phase 14 11-D4: from Android 11 (API 30) the persistent log no longer runs a `logcat` child for the whole life of
 * the process. What it gave the bug report is taken from the platform instead:
 * - a crash's stack trace: written by the app's own uncaught-exception handler as it happens (then the previous
 *   handler, Crashlytics and the system's, runs as before);
 * - why the previous process ended (crash, native crash, ANR with its main-thread trace, low memory, …): read from
 *   `ActivityManager.getHistoricalProcessExitReasons` on the next start.
 * Below API 30 the logcat capture stays as it was.
 */

/** The parts of an `ApplicationExitInfo` the log keeps (a plain value, so the choice is testable off-device). */
internal data class ExitReasonRecord(
    val timestamp: Long,
    val reason: Int,
    val status: Int,
    val importance: Int,
    val processName: String,
    val description: String?,
    /** The ANR's thread dump, read lazily (other reasons have none worth keeping). */
    val trace: () -> String? = { null },
)

// ApplicationExitInfo.REASON_* (API 30), written out so this file needs no API-30 class to compile against.
internal const val EXIT_REASON_LOW_MEMORY = 3
internal const val EXIT_REASON_CRASH = 4
internal const val EXIT_REASON_CRASH_NATIVE = 5
internal const val EXIT_REASON_ANR = 6
internal const val EXIT_REASON_INITIALIZATION_FAILURE = 7
internal const val EXIT_REASON_EXCESSIVE_RESOURCE_USAGE = 9

/** The exits a bug report needs: the app went away without the user or the app itself ending it. */
private val keptExitReasons = mapOf(
    EXIT_REASON_LOW_MEMORY to "LOW_MEMORY",
    EXIT_REASON_CRASH to "CRASH",
    EXIT_REASON_CRASH_NATIVE to "CRASH_NATIVE",
    EXIT_REASON_ANR to "ANR",
    EXIT_REASON_INITIALIZATION_FAILURE to "INITIALIZATION_FAILURE",
    EXIT_REASON_EXCESSIVE_RESOURCE_USAGE to "EXCESSIVE_RESOURCE_USAGE",
)

/** An ANR dump is long; its head holds the main thread, which is what explains the ANR. */
internal const val EXIT_TRACE_MAX_LINES = 200

/** On the first start with this code, exits older than this are history, not "the last time it fell". */
internal const val EXIT_FIRST_LOOK_BACK_MILLIS = 24L * 60 * 60 * 1000

/**
 * The log text for this process's exits after [lastSeen] (oldest first), and the newest timestamp seen (to store,
 * so the next start does not record them again). Exits of the app's other process are left to that process.
 */
internal fun exitReasonLogText(records: List<ExitReasonRecord>, processName: String, lastSeen: Long): Pair<String, Long> {
    val mine = records.filter { it.processName == processName && it.timestamp > lastSeen }.sortedBy { it.timestamp }
    val newest = mine.maxOfOrNull { it.timestamp } ?: lastSeen
    val text = mine.filter { it.reason in keptExitReasons }.joinToString("") { record ->
        val head = "前回の終了: reason=${keptExitReasons.getValue(record.reason)} status=${record.status} " +
            "importance=${record.importance} time=${record.timestamp} description=${record.description.orEmpty()}\n"
        val trace = if (record.reason == EXIT_REASON_ANR) {
            record.trace()?.lineSequence()?.take(EXIT_TRACE_MAX_LINES)?.joinToString("\n")?.takeIf { it.isNotBlank() }
        } else null
        head + (trace?.let { "$it\n" } ?: "")
    }
    return text to newest
}

/** The persistent-log text of an uncaught exception, as the system prints it ("FATAL EXCEPTION: thread"). */
internal fun uncaughtExceptionLogText(threadName: String, stackTrace: String): String =
    "FATAL EXCEPTION: $threadName\n$stackTrace"

/** A process name as a file-name part (the `:ai` process is "com.valoser.futacha:ai"). */
internal fun exitMarkerFileName(processName: String): String =
    "persistent_exit_reason_last_" + processName.replace(Regex("[^A-Za-z0-9._-]"), "_")
