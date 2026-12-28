package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.text.replaceEach
import com.valoser.futacha.shared.text.REGEX_ANY
import com.valoser.futacha.shared.text.REGEX_SPACE

/**
 * Levels kept in the persistent Android log. Debuggable builds keep every
 * level for diagnosis; release builds keep only warnings, errors and the
 * crash/error logcat records (S-4).
 */
internal fun shouldPersistAndroidLogLevel(level: String, debuggable: Boolean): Boolean =
    debuggable || (level != "DEBUG" && level != "INFO")

private val logUrlPattern = Regex(
    """(?<![A-Za-z0-9_])([A-Za-z][A-Za-z0-9+.\-]{1,15})://(?:[^${REGEX_SPACE}/?#"'<>@]*@)?([^${REGEX_SPACE}/?#"'<>]*)([^${REGEX_SPACE}"'<>]*)"""
)
private val logQueryPattern = Regex("""\?[^${REGEX_SPACE}"'<>?]*=[^${REGEX_SPACE}"'<>]*""")

/**
 * Removes what a URL can reveal beyond its server: user info, path, query and
 * fragment (thread numbers, search words, SAF folder names, keys). The scheme
 * and host stay so a failing server can still be told apart. A bare query
 * string (`?key=value`) is removed as well.
 */
/**
 * What a parser quotes of its input in an error ("JSON input: ..." from kotlinx.serialization), cut up to the next stack
 * frame or cause, in a message and in a stack trace alike. A second line of defence only: the quote's wording and place
 * are not promised, and text before it may hold the same values, so the paths that hold secrets log no message at all
 * (Logger.secretFailure).
 */
internal fun censorQuotedInput(text: String): String =
    if (QUOTED_INPUT_MARKER !in text) text else text.replace(quotedInputPattern, "$QUOTED_INPUT_MARKER (not logged)")

private const val QUOTED_INPUT_MARKER = "JSON input:"
private val quotedInputPattern = Regex("""JSON input:${REGEX_ANY}*?(?=\n[${REGEX_SPACE}]*at |\nCaused by:|\nSuppressed:|\z)""")

internal fun redactLogUrls(text: String): String =
    logUrlPattern.replaceEach(text) { match ->
        val (scheme, host, rest) = match.destructured
        if (rest.isEmpty()) "$scheme://$host" else "$scheme://$host/…"
    }.replace(logQueryPattern, "?…")

/** The message part of a `-v time` logcat line ("... E/Tag( pid): message"). */
internal fun logcatLineMessage(line: String): String? {
    val levelIndex = line.indexOf(" E/")
    if (levelIndex < 0) return null
    val open = line.indexOf('(', levelIndex + 3).takeIf { it > levelIndex + 3 } ?: return null
    val close = line.indexOf("):", open).takeIf { it >= 0 } ?: return null
    return line.substring(close + 2).removePrefix(" ")
}

/**
 * Logger.e writes its record directly and through android.util.Log; the live
 * logcat capture then sees the same lines again. Each Logger.e line is
 * expected here once and its logcat copy is skipped, so the error is stored
 * once (F-7). Unmatched expectations are dropped oldest first.
 */
internal class LogcatEchoFilter(private val capacity: Int = 2_048) {
    private val pending = ArrayDeque<String>()
    private val counts = HashMap<String, Int>()

    @Synchronized
    fun expect(tag: String, text: String) {
        text.split('\n').forEach { line ->
            val key = key(tag, line)
            pending.addLast(key)
            counts[key] = (counts[key] ?: 0) + 1
            while (pending.size > capacity) release(pending.removeFirst())
        }
    }

    /** True when [line] is the logcat copy of an expected Logger.e line. */
    @Synchronized
    fun consumeIfEcho(line: String): Boolean {
        val tag = logcatLineTag(line) ?: return false
        val message = logcatLineMessage(line) ?: return false
        val key = key(tag, message)
        if ((counts[key] ?: 0) == 0) return false
        pending.remove(key)
        release(key)
        return true
    }

    private fun release(key: String) {
        val remaining = (counts[key] ?: return) - 1
        if (remaining <= 0) counts.remove(key) else counts[key] = remaining
    }

    private fun key(tag: String, line: String) = tag.trim() + '\u0000' + line.trimEnd()
}

/**
 * The part of the crash buffer that was not stored yet. The crash buffer keeps
 * earlier crashes; appending the whole buffer after each new crash stored the
 * old ones again (F-7). Lines carry a timestamp and pid, so the last stored
 * line marks where the new records begin. When it is gone (buffer rotated,
 * reboot) everything is new.
 */
internal fun unseenRetainedCrashLines(retained: String, lastStoredLine: String?): String {
    val lines = retained.lines().filter { it.isNotBlank() }
    if (lastStoredLine.isNullOrBlank()) return lines.joinToString("\n")
    val index = lines.lastIndexOf(lastStoredLine)
    return (if (index < 0) lines else lines.drop(index + 1)).joinToString("\n")
}

/**
 * What a release build prints to logcat: warnings and errors only, with addresses cut down to their host
 * (another app with READ_LOGS, or a bug report, could read the full text). Null when the line is not printed.
 */
/**
 * The text `Log.e(tag, message, throwable)` would print (message, newline, stack trace), with the stack trace's
 * addresses cut to their host in release builds: exception texts (a Ktor timeout's "[url=...]") carry full URLs.
 */
internal fun androidLogcatErrorText(printedMessage: String, stackTrace: String?, debuggable: Boolean): String = when {
    stackTrace == null -> printedMessage
    debuggable -> printedMessage + "\n" + stackTrace
    else -> printedMessage + "\n" + redactLogUrls(stackTrace)
}

/** A logcat entry is cut at about 4 KB (logd's limit, in UTF-8 bytes); stay below it with room for the header. */
internal const val LOGCAT_ENTRY_MAX_BYTES = 4_000

/**
 * [text] in logcat-sized entries, broken at line ends like Log.e(tag, msg, throwable) does, so a long stack trace
 * keeps its root cause. A single line over the limit is broken inside the line. Joined with newlines, the pieces
 * give back [text] except at those inner breaks.
 */
internal fun androidLogcatEntries(text: String, maxBytes: Int = LOGCAT_ENTRY_MAX_BYTES): List<String> {
    fun bytes(value: String) = value.encodeToByteArray().size
    val pieces = text.split('\n').flatMap { line ->
        if (bytes(line) <= maxBytes) listOf(line)
        else buildList {
            val current = StringBuilder()
            var currentBytes = 0
            var index = 0
            while (index < line.length) {
                val codePointLength = if (line[index].isHighSurrogate() && index + 1 < line.length) 2 else 1
                val unit = line.substring(index, index + codePointLength)
                val unitBytes = bytes(unit)
                if (currentBytes + unitBytes > maxBytes) { add(current.toString()); current.clear(); currentBytes = 0 }
                current.append(unit); currentBytes += unitBytes
                index += codePointLength
            }
            add(current.toString())
        }
    }
    val entries = mutableListOf<String>()
    val current = StringBuilder()
    var currentBytes = -1
    for (piece in pieces) {
        val pieceBytes = bytes(piece)
        if (currentBytes >= 0 && currentBytes + 1 + pieceBytes > maxBytes) {
            entries += current.toString(); current.clear(); currentBytes = -1
        }
        if (currentBytes >= 0) { current.append('\n'); currentBytes += 1 }
        current.append(piece); currentBytes = maxOf(currentBytes, 0) + pieceBytes
    }
    entries += current.toString()
    return entries
}

internal fun androidLogcatMessage(level: String, message: String, debuggable: Boolean): String? = when {
    debuggable -> message
    level == "DEBUG" || level == "INFO" -> null
    else -> redactLogUrls(message)
}
