package com.valoser.futacha.shared.network.url

/**
 * Phase 14 11-D1b: percent-encoding and -decoding for the strings the app puts into URLs and form bodies. The
 * results are byte-for-byte those of the copied Ktor code this replaces (UrlWireFormatPinTest; the Ktor 3.6.2 goldens
 * in UrlCodecTest). OkHttp's HttpUrl builds and parses URLs but offers no encoder of its own for a single string, and
 * its query encoding writes a space as %20 where the app has always sent `+`; so the encoders are these few lines.
 * Derived from Ktor 3.6.2 ktor-http (Copyright 2014-2026 JetBrains s.r.o and contributors, Apache License 2.0).
 */

private const val HEX = "0123456789ABCDEF"

private fun isAlphaNumeric(code: Int) = code in 'a'.code..'z'.code || code in 'A'.code..'Z'.code || code in '0'.code..'9'.code

/** RFC 3986 general delimiters, sub-delimiters and unreserved marks: kept by [encodeURLQueryComponent]. */
private const val QUERY_KEPT = ":/?#[]@!$&'()*,;=-._~+"

/** `pchar` marks: kept by [encodeURLPathPart]. */
private const val PATH_KEPT = ":@!$&'()*+,;=-._~"

/** Unreserved marks: kept by [encodeURLParameter]. */
private const val PARAMETER_KEPT = "-._~"

private fun StringBuilder.appendPercent(byte: Byte) {
    val code = byte.toInt() and 0xff
    append('%').append(HEX[code shr 4]).append(HEX[code and 0xf])
}

/** A query parameter's name or value: only letters, digits and `-._~` stay as they are. */
fun String.encodeURLParameter(spaceToPlus: Boolean = false): String {
    val bytes = toByteArray(Charsets.UTF_8)
    return buildString(bytes.size) {
        for (byte in bytes) {
            val code = byte.toInt()
            when {
                code >= 0 && (isAlphaNumeric(code) || code.toChar() in PARAMETER_KEPT) -> append(code.toChar())
                spaceToPlus && code == ' '.code -> append('+')
                else -> appendPercent(byte)
            }
        }
    }
}

/** A query component; with [encodeFull] only letters and digits stay as they are. */
fun String.encodeURLQueryComponent(encodeFull: Boolean = false, spaceToPlus: Boolean = false): String {
    val bytes = toByteArray(Charsets.UTF_8)
    return buildString(bytes.size) {
        for (byte in bytes) {
            val code = byte.toInt()
            when {
                code == ' '.code -> if (spaceToPlus) append('+') else append("%20")
                code >= 0 && (isAlphaNumeric(code) || (!encodeFull && code.toChar() in QUERY_KEPT)) -> append(code.toChar())
                else -> appendPercent(byte)
            }
        }
    }
}

/** One path segment: `/` is escaped too. */
fun String.encodeURLPathPart(): String = encodeURLPath(encodeSlash = true)

/** A path; `/` kept unless [encodeSlash]; with [encodeEncoded] false a valid `%xx` escape is kept as it is. */
internal fun String.encodeURLPath(encodeSlash: Boolean = false, encodeEncoded: Boolean = true): String = buildString {
    var index = 0
    val text = this@encodeURLPath
    while (index < text.length) {
        val current = text[index]
        if (!encodeSlash && current == '/') {
            append(current)
            index++
            continue
        }
        if (!encodeEncoded && current == '%' && index + 2 < text.length && hexValue(text[index + 1]) != -1 && hexValue(text[index + 2]) != -1) {
            append(text, index, index + 3)
            index += 3
            continue
        }
        if (current.code < 0x80) {
            if (isAlphaNumeric(current.code) || current in PATH_KEPT) append(current) else appendPercent(current.code.toByte())
            index++
            continue
        }
        // A surrogate takes the next char with it; a broken pair throws (CharacterCodingException), as before.
        val size = if (current.isSurrogate()) 2 else 1
        val buffer = Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(text, index, index + size))
        while (buffer.hasRemaining()) appendPercent(buffer.get())
        index += size
    }
}

/** A broken `%` escape. */
class URLDecodeException(message: String) : Exception(message)

/** Decodes `%xx` escapes (UTF-8); `+` stays `+`. */
fun String.decodeURLPart(): String = decodePercent(0, length, plusIsSpace = false)

/** Decodes `%xx` escapes (UTF-8) of [start] until [end]; with [plusIsSpace] a `+` becomes a space. */
fun String.decodeURLQueryComponent(start: Int = 0, end: Int = length, plusIsSpace: Boolean = false): String =
    decodePercent(start, end, plusIsSpace)

private fun hexValue(c: Char) = when (c) {
    in '0'..'9' -> c - '0'
    in 'A'..'F' -> c - 'A' + 10
    in 'a'..'f' -> c - 'a' + 10
    else -> -1
}

/** The messages name the whole string and the index in it, as Ktor's did. */
private fun String.decodePercent(start: Int, end: Int, plusIsSpace: Boolean): String {
    var first = -1
    for (i in start until end) if (this[i] == '%' || (plusIsSpace && this[i] == '+')) { first = i; break }
    if (first < 0) return if (start == 0 && end == length) this else substring(start, end)
    val out = StringBuilder(end - start)
    out.append(this, start, first)
    var index = first
    while (index < end) {
        val c = this[index]
        when {
            plusIsSpace && c == '+' -> { out.append(' '); index++ }
            c == '%' -> {
                // A run of escapes is one byte sequence, so a character split over several escapes decodes whole.
                val bytes = java.io.ByteArrayOutputStream()
                while (index < end && this[index] == '%') {
                    if (index + 2 >= end) throw URLDecodeException("Incomplete trailing HEX escape: ${substring(index)}, in $this at $index")
                    val high = hexValue(this[index + 1])
                    val low = hexValue(this[index + 2])
                    if (high == -1 || low == -1) {
                        throw URLDecodeException("Wrong HEX escape: %${this[index + 1]}${this[index + 2]}, in $this, at $index")
                    }
                    bytes.write(high * 16 + low)
                    index += 3
                }
                out.append(bytes.toByteArray().decodeToString())
            }
            else -> { out.append(c); index++ }
        }
    }
    return out.toString()
}

/** `application/x-www-form-urlencoded`, UTF-8: duplicates and empty values kept, a null value writes the name alone. */
fun List<Pair<String, String?>>.formUrlEncode(): String = joinToString("&") { (name, value) ->
    val key = name.encodeURLParameter(spaceToPlus = true)
    if (value == null) key else "$key=${value.encodeURLParameter(spaceToPlus = true)}"
}
