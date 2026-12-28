/*
 * Phase 14 11-D1c: the Set-Cookie reading and the cookie / HTTP date reading the app keeps from Ktor 3.6.2
 * (ktor-http, ktor-utils; Copyright 2014-2026 JetBrains s.r.o and contributors, Apache License 2.0), cut down to what
 * the cookie store and the OpenAI Retry-After reading use. The answers are those of the copy it replaces (the Ktor
 * 3.6.2 goldens cookies_match / dates_match in SetCookieTest); 11-D1a kept this instead of OkHttp's Cookie.parse,
 * which drops `Domain=.2chan.net` without the public suffix list and reads quoted values differently.
 */

package com.valoser.futacha.shared.network.cookie

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.network.url.decodeURLQueryComponent
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** A point in time, in milliseconds since the epoch (UTC). Only the timestamp is used. */
data class GMTDate(val timestamp: Long)

enum class CookieEncoding { RAW, DQUOTES, URI_ENCODING, BASE64_ENCODING }

data class Cookie(
    val name: String,
    val value: String,
    val encoding: CookieEncoding = CookieEncoding.URI_ENCODING,
    val maxAge: Int? = null,
    val expires: GMTDate? = null,
    val domain: String? = null,
    val path: String? = null,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val extensions: Map<String, String?> = emptyMap(),
)

private val loweredPartNames = setOf("max-age", "expires", "domain", "path", "secure", "httponly", "\$x-enc")

/** One Set-Cookie header value, read as Ktor's client read it. */
fun parseServerSetCookieHeader(cookiesHeader: String): Cookie {
    val asMap = clientCookies(cookiesHeader).toMap()
    val first = asMap.entries.first { !it.key.startsWith("$") }
    val encoding = asMap["\$x-enc"]?.let { CookieEncoding.valueOf(it) } ?: CookieEncoding.RAW
    val loweredMap = asMap.mapKeys { it.key.lowercaseAscii() }
    return Cookie(
        name = first.key,
        value = decodeCookieValue(first.value, encoding),
        encoding = encoding,
        maxAge = loweredMap["max-age"]?.toMaxAgeOrNull(),
        expires = runCatching { loweredMap["expires"]?.fromCookieToGmtDate() }.getOrNull(),
        domain = loweredMap["domain"],
        path = loweredMap["path"],
        secure = "secure" in loweredMap,
        httpOnly = "httponly" in loweredMap,
        extensions = asMap.filterKeys { it.lowercaseAscii() !in loweredPartNames && it != first.key },
    )
}

private val clientCookieHeaderPattern = """(^|;)[${REGEX_SPACE}]*([^;=\{\}${REGEX_SPACE}]+)[${REGEX_SPACE}]*(=[${REGEX_SPACE}]*("[^"]*"|[^;]*))?""".toRegex()

private fun clientCookies(cookiesHeader: String): Sequence<Pair<String, String>> =
    clientCookieHeaderPattern.eachMatch(cookiesHeader)
        .map { (it.groups[2]?.value ?: "") to (it.groups[4]?.value ?: "") }
        .map { cookie ->
            if (cookie.second.startsWith("\"") && cookie.second.endsWith("\"")) cookie.copy(second = cookie.second.removeSurrounding("\""))
            else cookie
        }

@OptIn(ExperimentalEncodingApi::class)
private fun decodeCookieValue(encodedValue: String, encoding: CookieEncoding): String = when (encoding) {
    CookieEncoding.RAW, CookieEncoding.DQUOTES -> when {
        encodedValue.trimStart().startsWith("\"") && encodedValue.trimEnd().endsWith("\"") -> encodedValue.trim().removeSurrounding("\"")
        else -> encodedValue
    }
    CookieEncoding.URI_ENCODING -> encodedValue.decodeURLQueryComponent(plusIsSpace = true)
    CookieEncoding.BASE64_ENCODING -> Base64.decode(encodedValue).decodeToString()
}

private fun String.toMaxAgeOrNull(): Int? {
    val digitsStart = if (startsWith('-')) 1 else 0
    if (digitsStart > lastIndex) return null
    for (index in digitsStart..lastIndex) {
        if (this[index] !in '0'..'9') return null
    }
    if (digitsStart == 1) return 0
    return toLongOrNull()?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: Int.MAX_VALUE
}

/** Ktor's toLowerCasePreservingASCIIRules: A-Z lowered, other ASCII kept, the rest by Char.lowercaseChar(). */
internal fun String.lowercaseAscii(): String = buildString(length) {
    for (ch in this@lowercaseAscii) {
        append(
            when (ch) {
                in 'A'..'Z' -> ch + 32
                in '\u0000'..'\u007f' -> ch
                else -> ch.lowercaseChar()
            },
        )
    }
}

// ---- dates --------------------------------------------------------------------------------------------------------

private enum class Month(val value: String) { JAN("Jan"), FEB("Feb"), MAR("Mar"), APR("Apr"), MAY("May"), JUN("Jun"), JUL("Jul"), AUG("Aug"), SEP("Sep"), OCT("Oct"), NOV("Nov"), DEC("Dec") }

private val GMT_TIMEZONE = TimeZone.getTimeZone("GMT")

/** The instant of these GMT date and time fields; out-of-range fields roll over as java.util.Calendar does. */
private fun gmtDate(seconds: Int, minutes: Int, hours: Int, dayOfMonth: Int, month: Month, year: Int): GMTDate {
    val calendar = Calendar.getInstance(GMT_TIMEZONE, Locale.ROOT).apply {
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, month.ordinal)
        set(Calendar.DAY_OF_MONTH, dayOfMonth)
        set(Calendar.HOUR_OF_DAY, hours)
        set(Calendar.MINUTE, minutes)
        set(Calendar.SECOND, seconds)
        set(Calendar.MILLISECOND, 0)
    }
    return GMTDate(calendar.timeInMillis + calendar.get(Calendar.ZONE_OFFSET) + calendar.get(Calendar.DST_OFFSET))
}

private val HTTP_DATE_FORMATS = listOf(
    "***, dd MMM YYYY hh:mm:ss zzz",
    "****, dd-MMM-YYYY hh:mm:ss zzz",
    "*** MMM d hh:mm:ss YYYY",
    "***, dd-MMM-YYYY hh:mm:ss zzz",
    "***, dd-MMM-YYYY hh-mm-ss zzz",
    "***, dd MMM YYYY hh:mm:ss zzz",
    "*** dd-MMM-YYYY hh:mm:ss zzz",
    "*** dd MMM YYYY hh:mm:ss zzz",
    "*** dd-MMM-YYYY hh-mm-ss zzz",
    "***,dd-MMM-YYYY hh:mm:ss zzz",
    "*** MMM d YYYY hh:mm:ss zzz",
)

/**
 * An HTTP date in a cookie's Expires, read leniently as Ktor did (a day past its month rolls over); throws when no known
 * format fits. Never for a wait: Retry-After is read by the strict `httpDateMillis` (`RetryAfterArchitectureTest`).
 */
internal fun String.fromHttpToGmtDate(): GMTDate = with(trim()) {
    // As before, the patterns read the string as given (not trimmed); only the message uses the trimmed text.
    for (format in HTTP_DATE_FORMATS) {
        parseWithPattern(format, this@fromHttpToGmtDate)?.let { return it }
    }
    error("Failed to parse date: $this")
}

/** A cookie's Expires (RFC 6265 date reading, then the HTTP formats). */
internal fun String.fromCookieToGmtDate(): GMTDate = with(trim()) {
    parseCookieDate(this) ?: fromHttpToGmtDate()
}

/** One fixed pattern (s m h d M Y z, `*` any character), or null where it does not fit. */
private fun parseWithPattern(pattern: String, dateString: String): GMTDate? {
    var seconds: Int? = null
    var minutes: Int? = null
    var hours: Int? = null
    var dayOfMonth: Int? = null
    var month: Month? = null
    var year: Int? = null
    fun handle(type: Char, chunk: String) {
        when (type) {
            's' -> seconds = chunk.toInt()
            'm' -> minutes = chunk.toInt()
            'h' -> hours = chunk.toInt()
            'd' -> dayOfMonth = chunk.toInt()
            'M' -> month = Month.entries.find { it.value == chunk } ?: error("Invalid month: $chunk")
            'Y' -> year = chunk.toInt()
            'z' -> check(chunk == "GMT")
            '*' -> Unit
            else -> check(chunk.all { it == type })
        }
    }
    var start = 0
    var current = pattern[start]
    var chunkStart = 0
    var index = 1
    try {
        while (index < pattern.length) {
            if (pattern[index] == current) {
                index++
                continue
            }
            val chunkEnd = chunkStart + index - start
            handle(current, dateString.substring(chunkStart, chunkEnd))
            chunkStart = chunkEnd
            start = index
            current = pattern[index]
            index++
        }
        if (chunkStart < dateString.length) handle(current, dateString.substring(chunkStart))
    } catch (_: Throwable) {
        return null
    }
    return gmtDate(seconds!!, minutes!!, hours!!, dayOfMonth!!, month!!, year!!)
}

// RFC 6265 section 5.1.1.
private fun Char.isDelimiter(): Boolean =
    this == '\u0009' || this in ' '..'/' || this in ';'..'@' || this in '['..'`' || this in '{'..'~'

private fun Char.isNonDelimiter(): Boolean =
    this in '\u0000'..'\u0008' || this in '\u000a'..'\u001f' || this in '0'..'9' || this == ':' ||
        this in 'a'..'z' || this in 'A'..'Z' || this in '\u007f'..'ÿ'

private fun Char.isOctet(): Boolean = this in '\u0000'..'ÿ'
private fun Char.isNonDigit(): Boolean = this in '\u0000'..'/' || this in 'J'..'ÿ'
private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

private class Lexer(val source: String) {
    var index = 0
    val hasRemaining: Boolean get() = index < source.length
    fun test(predicate: (Char) -> Boolean): Boolean = index < source.length && predicate(source[index])
    fun accept(predicate: (Char) -> Boolean): Boolean = test(predicate).also { if (it) index++ }
    fun acceptWhile(predicate: (Char) -> Boolean): Boolean {
        if (!test(predicate)) return false
        while (test(predicate)) index++
        return true
    }
}

/** Up to [max] digits (at least [min]), or null; then a non-digit may start ignored trailing characters. */
private fun Lexer.digits(min: Int, max: Int): Int? {
    val start = index
    repeat(min) { if (!accept { it.isAsciiDigit() }) return null }
    repeat(max - min) { accept { it.isAsciiDigit() } }
    return source.substring(start, index).toInt()
}

private fun Lexer.skipTrailing() {
    if (accept { it.isNonDigit() }) acceptWhile { it.isOctet() }
}

private fun parseCookieDate(source: String): GMTDate? {
    var seconds: Int? = null
    var minutes: Int? = null
    var hours: Int? = null
    var dayOfMonth: Int? = null
    var month: Month? = null
    var year: Int? = null
    fun handleToken(token: String) {
        if (hours == null || minutes == null || seconds == null) {
            val lexer = Lexer(token)
            val h = lexer.digits(1, 2)
            if (h != null && lexer.accept { it == ':' }) {
                val m = lexer.digits(1, 2)
                if (m != null && lexer.accept { it == ':' }) {
                    val s = lexer.digits(1, 2)
                    if (s != null) {
                        lexer.skipTrailing()
                        hours = h; minutes = m; seconds = s
                        return
                    }
                }
            }
        }
        if (dayOfMonth == null) {
            val lexer = Lexer(token)
            val day = lexer.digits(1, 2)
            if (day != null) {
                lexer.skipTrailing()
                dayOfMonth = day
                return
            }
        }
        if (month == null && token.length >= 3) {
            Month.entries.firstOrNull { token.startsWith(it.value, ignoreCase = true) }?.let {
                month = it
                return
            }
        }
        if (year == null) {
            val lexer = Lexer(token)
            val y = lexer.digits(2, 4)
            if (y != null) {
                lexer.skipTrailing()
                year = y
                return
            }
        }
    }
    val lexer = Lexer(source)
    lexer.acceptWhile { it.isDelimiter() }
    val inToken: (Char) -> Boolean = { it.isNonDelimiter() || !it.isOctet() }
    while (lexer.hasRemaining) {
        if (lexer.test(inToken)) {
            val start = lexer.index
            lexer.acceptWhile(inToken)
            handleToken(source.substring(start, lexer.index))
            lexer.acceptWhile { it.isDelimiter() }
        }
    }
    when (year) {
        in 70..99 -> year = year!! + 1900
        in 0..69 -> year = year!! + 2000
    }
    if (dayOfMonth == null || month == null || year == null || hours == null || minutes == null || seconds == null) return null
    if (dayOfMonth !in 1..31 || year!! < 1601 || hours!! > 23 || minutes!! > 59 || seconds!! > 59) return null
    return gmtDate(seconds!!, minutes!!, hours!!, dayOfMonth!!, month!!, year!!)
}
