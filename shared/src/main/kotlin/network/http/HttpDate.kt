package com.valoser.futacha.shared.network.http

import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * An HTTP date as RFC 9110 §5.6.7 defines it, in epoch milliseconds, or null when the text is not one. For waits
 * (Retry-After): the cookie reading of dates (`fromCookieToGmtDate`) is lenient on purpose and rolls a day that does
 * not exist (11月36日) over into the next month; a wait read that way came out as if a real date had been sent.
 *
 * The three forms, each exactly:
 * - IMF-fixdate `Sun, 06 Nov 1994 08:49:37 GMT`
 * - RFC 850 `Sunday, 06-Nov-94 08:49:37 GMT`: the two-digit year is the latest year with those last two digits whose
 *   whole timestamp (month, day and time too, not the year alone) is not more than 50 years after [nowMillis]
 * - asctime `Sun Nov  6 08:49:37 1994`: the day is a space and one digit, or two digits
 *
 * Names are case-sensitive, the day must exist in its month (leap years counted), the hour is 0–23, the minute 0–59 and
 * the second 0–60 (60: a leap second, read as the next second). The day name is checked against the names, not the
 * date. Never throws.
 */
fun httpDateMillis(text: String, nowMillis: Long): Long? {
    IMF_FIXDATE.matchEntire(text)?.let { m ->
        val (dayName, day, month, year, h, min, s) = m.destructured
        if (dayName !in SHORT_DAY_NAMES) return null
        return instant(year.toInt(), month, day.toInt(), h, min, s)
    }
    RFC_850.matchEntire(text)?.let { m ->
        val (dayName, day, month, year, h, min, s) = m.destructured
        if (dayName !in LONG_DAY_NAMES) return null
        val fullYear = fullYearOf(year.toInt(), month, day.toInt(), h.toInt(), min.toInt(), s.toInt(), nowMillis) ?: return null
        return instant(fullYear, month, day.toInt(), h, min, s)
    }
    ASCTIME.matchEntire(text)?.let { m ->
        val (dayName, month, day, h, min, s, year) = m.destructured
        if (dayName !in SHORT_DAY_NAMES) return null
        return instant(year.toInt(), month, day.trim().toInt(), h, min, s)
    }
    return null
}

private val IMF_FIXDATE = Regex("""([A-Za-z]{3}), ([0-9]{2}) ([A-Za-z]{3}) ([0-9]{4}) ([0-9]{2}):([0-9]{2}):([0-9]{2}) GMT""")
private val RFC_850 = Regex("""([A-Za-z]{6,9}), ([0-9]{2})-([A-Za-z]{3})-([0-9]{2}) ([0-9]{2}):([0-9]{2}):([0-9]{2}) GMT""")
private val ASCTIME = Regex("""([A-Za-z]{3}) ([A-Za-z]{3}) ( [0-9]|[0-9]{2}) ([0-9]{2}):([0-9]{2}):([0-9]{2}) ([0-9]{4})""")

private val SHORT_DAY_NAMES = setOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val LONG_DAY_NAMES = setOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60
private const val MINUTES_PER_HOUR = 60
private const val HOURS_PER_DAY = 24
private const val LEAP_SECOND = 60
private const val CENTURY = 100
private const val HALF_CENTURY_YEARS = 50

/**
 * RFC 9110: a timestamp that would be more than 50 years in the future is the most recent past year with the same last
 * two digits. Compared field by field (year, month, day, hour, minute, second) with the moment 50 years after now, so
 * the last day of a year 50 years ahead counts as the future it is; a year compared alone let it through and a date
 * read as 2076-12-31 on 2026-01-01 asked for the longest wait. Null when the month name is not one.
 */
private fun fullYearOf(twoDigits: Int, monthName: String, day: Int, hour: Int, minute: Int, second: Int, nowMillis: Long): Int? {
    val month = monthNumber(monthName) ?: return null
    val limit = java.time.Instant.ofEpochMilli(nowMillis).atZone(ZoneOffset.UTC).toLocalDateTime().plusYears(HALF_CENTURY_YEARS.toLong())
    val limitFields = longArrayOf(
        limit.year.toLong(), limit.monthValue.toLong(), limit.dayOfMonth.toLong(),
        limit.hour.toLong(), limit.minute.toLong(), limit.second.toLong()
    )
    // The latest candidate first: the century of the limit, then the one before it.
    val limitCentury = limit.year - Math.floorMod(limit.year, CENTURY)
    for (year in listOf(limitCentury + twoDigits, limitCentury - CENTURY + twoDigits)) {
        val fields = longArrayOf(year.toLong(), month.toLong(), day.toLong(), hour.toLong(), minute.toLong(), second.toLong())
        if (compareFields(fields, limitFields) <= 0) return year
    }
    return null
}

/** 1–12 for a month name as RFC 9110 writes it (case-sensitive), or null. */
private fun monthNumber(name: String): Int? {
    val month = MONTHS.indexOf(name) + 1
    return month.takeIf { it > 0 }
}

private fun compareFields(a: LongArray, b: LongArray): Int {
    for (i in a.indices) {
        val c = a[i].compareTo(b[i])
        if (c != 0) return c
    }
    return 0
}

private fun instant(year: Int, monthName: String, day: Int, hour: String, minute: String, second: String): Long? {
    val month = monthNumber(monthName) ?: return null
    val h = hour.toInt()
    val min = minute.toInt()
    val s = second.toInt()
    if (h >= HOURS_PER_DAY || min >= MINUTES_PER_HOUR || s > LEAP_SECOND) return null
    val date = try {
        LocalDate.of(year, month, day) // refuses a day the month does not have (no rolling over)
    } catch (_: DateTimeException) {
        return null
    }
    val seconds = date.toEpochDay() * HOURS_PER_DAY * MINUTES_PER_HOUR * SECONDS_PER_MINUTE +
        (h * MINUTES_PER_HOUR + min) * SECONDS_PER_MINUTE + s
    return seconds * MILLIS_PER_SECOND
}
