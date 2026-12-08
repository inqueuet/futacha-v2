package com.valoser.futacha.shared.util

const val PERSISTENT_ERROR_LOG_FILE_NAME = "error_log.txt"
const val PERSISTENT_ERROR_LOG_MAX_BYTES = 10L * 1024L * 1024L

fun shouldResetPersistentLog(currentSizeBytes: Long): Boolean =
    currentSizeBytes > PERSISTENT_ERROR_LOG_MAX_BYTES

internal fun formatPersistentLogLine(level: String, tag: String, message: String): String {
    val safeTag = tag.replace('\n', ' ').replace('\r', ' ')
    val safeMessage = message.replace('\r', ' ').replace('\n', ' ')
    return "$level [$safeTag] $safeMessage\n"
}

/**
 * [message] as one log line per line of its own (a retained crash's stack trace), each with the level and tag; a
 * trailing line break adds no empty line. One line was all a crash became, every frame on it (audit 2026-12-08 S16-03).
 */
internal fun formatPersistentLogLines(level: String, tag: String, message: String): String =
    message.lines().let { lines -> if (lines.size > 1 && lines.last().isEmpty()) lines.dropLast(1) else lines }
        .joinToString("") { formatPersistentLogLine(level, tag, it) }
