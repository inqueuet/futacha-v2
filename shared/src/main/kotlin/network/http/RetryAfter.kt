package com.valoser.futacha.shared.network.http

/**
 * The wait a `Retry-After` header asks for, in milliseconds: a number of seconds (a fraction rounded up, as OpenAI
 * sends them) or an HTTP date counted from [nowMillis] (one already past is 0). Null when there is none or it cannot be
 * read (negative, not a number, not one of the three HTTP date forms, a day that does not exist). At most [capMillis]. Every reader of the header comes here
 * (`RetryAfterArchitectureTest`): the image and original-media retries read seconds only and took a date for no wait,
 * retrying a server that had said when within a second or two.
 */
fun retryAfterMillis(value: String?, nowMillis: Long, capMillis: Long): Long? {
    require(capMillis >= 0) { "capMillis < 0" }
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (text.all { it.isDigit() || it == '.' }) return secondsTextMillis(text, capMillis)
    if (text.first().isDigit() || text.first() == '-' || text.first() == '+') return null
    // The strict reading (RFC 9110's three forms, a day that exists): never the cookies' lenient one.
    val at = httpDateMillis(text, nowMillis) ?: return null
    return (at - nowMillis).coerceIn(0L, capMillis)
}

/** [retryAfterMillis] in whole seconds, rounded up. A cap too large for milliseconds is no cap. */
fun retryAfterSeconds(value: String?, nowMillis: Long, capSeconds: Long): Long? {
    require(capSeconds >= 0) { "capSeconds < 0" }
    val capMillis = if (capSeconds > Long.MAX_VALUE / MILLIS_PER_SECOND) Long.MAX_VALUE else capSeconds * MILLIS_PER_SECOND
    return retryAfterMillis(value, nowMillis, capMillis)?.let { it / MILLIS_PER_SECOND + if (it % MILLIS_PER_SECOND != 0L) 1 else 0 }
}

private const val MILLIS_PER_SECOND = 1_000L
private const val MILLIS_DIGITS = 3
private const val DECIMAL_BASE = 10L

/**
 * Seconds written as digits with at most one point (`2`, `2.5`, `.5`, `2.`), in milliseconds, read as decimal text and
 * never through a floating-point number: the first three digits after the point are the milliseconds, and any non-zero
 * digit after them rounds up by one (2.007 is 2007 ms, 2.0071 is 2008 ms; a double made 2.007 into 2008). A number too
 * large for the cap is the cap (a value of 400 nines asks for the longest wait; as a double it was infinite and asked
 * for none). Null when the text is not that form (no digit, two points).
 */
private fun secondsTextMillis(text: String, capMillis: Long): Long? {
    val point = text.indexOf('.')
    if (point != text.lastIndexOf('.')) return null
    val whole = if (point < 0) text else text.substring(0, point)
    val fraction = if (point < 0) "" else text.substring(point + 1)
    if (whole.isEmpty() && fraction.isEmpty()) return null
    val wholeDigits = whole.trimStart('0')
    // More digits than any Long holds: past every cap.
    if (wholeDigits.length > Long.MAX_VALUE.toString().length - 1) return capMillis
    val seconds = wholeDigits.ifEmpty { "0" }.toLong()
    if (seconds > capMillis / MILLIS_PER_SECOND) return capMillis
    // The digits are read by position (the text is ASCII digits only): the first three are the milliseconds.
    var millisPart = 0L
    for (at in 0 until MILLIS_DIGITS) millisPart = millisPart * DECIMAL_BASE + (fraction.getOrNull(at)?.digitToInt() ?: 0)
    val roundUp = if ((MILLIS_DIGITS until fraction.length).any { fraction[it] != '0' }) 1L else 0L
    // seconds <= capMillis / 1000, so the whole part fits under the cap; the rest is added only up to the cap (adding it
    // first could pass Long.MAX_VALUE).
    val base = seconds * MILLIS_PER_SECOND
    return base + minOf(millisPart + roundUp, capMillis - base)
}
