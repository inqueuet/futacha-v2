package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.cookie.fromHttpToGmtDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull

/** The one reader of the Retry-After header: seconds or an HTTP date, never negative, never past the caller's cap. */
class RetryAfterTest {
    private val now = 1_000_000_000_000L // 2001-09-09T01:46:40Z

    @Test fun secondsAreReadAndRoundedUp() {
        assertEquals(30_000L, retryAfterMillis("30", now, 90_000))
        assertEquals(2_501L, retryAfterMillis(" 2.5001 ", now, 90_000))
        assertEquals(0L, retryAfterMillis("0", now, 90_000))
        assertEquals(90_000L, retryAfterMillis("3600", now, 90_000))
        assertEquals(31L, retryAfterSeconds("30.2", now, 3600))
    }

    /** A date was read as no wait by the image and original-media retries (seconds only). */
    @Test fun aDateIsCountedFromNow() {
        assertEquals(60_000L, retryAfterMillis("Sun, 09 Sep 2001 01:47:40 GMT", now, 90_000))
        assertEquals(90_000L, retryAfterMillis("Sun, 09 Sep 2001 03:00:00 GMT", now, 90_000))
        assertEquals(0L, retryAfterMillis("Sun, 09 Sep 2001 01:00:00 GMT", now, 90_000), "a date already past is no wait")
        assertEquals(120L, retryAfterSeconds("Sun, 09 Sep 2001 01:48:40 GMT", now, 3600))
    }

    /** RFC 9110 §5.6.7: the obsolete forms are read too; the same 7 s later is 7000 in each (RFC 850 and asctime were null). */
    @Test fun theThreeFormsOfOneInstantAskTheSameWait() {
        listOf(
            "Sun, 09 Sep 2001 01:46:47 GMT",
            "Sunday, 09-Sep-01 01:46:47 GMT",
            "Sun Sep  9 01:46:47 2001",
            "Sun Sep 09 01:46:47 2001",
        ).forEach { assertEquals(7_000L, retryAfterMillis(it, now, 90_000), it) }
        // asctime's one-digit day is a space and the digit; a single space before it is not the form.
        assertNull(retryAfterMillis("Sun Sep 9 01:46:47 2001", now, 90_000))
    }

    /** A two-digit year more than 50 years ahead is the most recent past one (now is 2001). */
    @Test fun aTwoDigitYearIsReadAroundNow() {
        val y2051 = java.time.LocalDate.of(2051, 1, 1).toEpochDay() * 86_400_000L
        val y1952 = java.time.LocalDate.of(1952, 1, 1).toEpochDay() * 86_400_000L
        assertEquals(y2051, httpDateMillis("Sunday, 01-Jan-51 00:00:00 GMT", now))
        assertEquals(y1952, httpDateMillis("Tuesday, 01-Jan-52 00:00:00 GMT", now))
        assertEquals(java.time.LocalDate.of(2000, 1, 1).toEpochDay() * 86_400_000L, httpDateMillis("Saturday, 01-Jan-00 00:00:00 GMT", now))
    }

    /**
     * The 50-year limit compares the whole timestamp, at each moment around it: exactly 50 years ahead and a second before
     * are that year, a second after is a century earlier. Before, the year alone was compared, and on 2026-01-01 a date of
     * 76-12-31 was read as 2076 and asked for the longest wait. The sweep runs from several "now"s, including a leap day,
     * a year's last second and a century's end.
     */
    @Test fun theFiftyYearLimitIsTheWholeTimestampAtEverySideOfIt() {
        val zone = java.time.ZoneOffset.UTC
        fun rfc850(t: java.time.LocalDateTime): String {
            val day = t.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
            val month = t.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
            return "%s, %02d-%s-%02d %02d:%02d:%02d GMT".format(day, t.dayOfMonth, month, t.year % 100, t.hour, t.minute, t.second)
        }
        var checked = 0
        for (nowAt in listOf(
            java.time.LocalDateTime.of(2026, 1, 1, 0, 0, 0), java.time.LocalDateTime.of(2026, 6, 15, 12, 30, 45),
            java.time.LocalDateTime.of(2028, 2, 29, 23, 59, 59), java.time.LocalDateTime.of(2049, 12, 31, 23, 59, 59),
            java.time.LocalDateTime.of(2050, 1, 1, 0, 0, 0), java.time.LocalDateTime.of(2099, 12, 31, 23, 59, 59),
        )) {
            val nowMillis = nowAt.toInstant(zone).toEpochMilli()
            val limit = nowAt.plusYears(50)
            for (offsetSeconds in listOf(-86_400L, -1L, 0L, 1L, 86_400L)) {
                val at = limit.plusSeconds(offsetSeconds)
                val expected = if (offsetSeconds <= 0) at else at.minusYears(100)
                val text = rfc850(at)
                // A day that only the later century has (29 February) is no answer in the earlier one.
                val expectedMillis = if (expected.dayOfMonth != at.dayOfMonth) null else expected.toInstant(zone).toEpochMilli()
                assertEquals(expectedMillis, httpDateMillis(text, nowMillis), "$text from $nowAt")
                checked++
            }
        }
        assertEquals(30, checked)
        // The case from the report: on 2026-01-01, the last second of 76 is 1976 and asks for no wait.
        val newYear2026 = java.time.LocalDateTime.of(2026, 1, 1, 0, 0).toInstant(zone).toEpochMilli()
        assertEquals(0L, retryAfterMillis("Thursday, 31-Dec-76 23:59:59 GMT", newYear2026, 60_000))
    }

    /**
     * Seconds are read as decimal text: every whole millisecond from 0 to 10 s is exact, one more non-zero digit adds
     * one, trailing zeros add none. Before, 2.007 s was 2008 ms (read as a double).
     */
    @Test fun everyMillisecondIsExactAndOnlyARealRemainderRoundsUp() {
        for (millis in 0L..10_000L) {
            val text = "%d.%03d".format(millis / 1000, millis % 1000)
            assertEquals(millis, retryAfterMillis(text, now, Long.MAX_VALUE), text)
            assertEquals(millis, retryAfterMillis(text + "000", now, Long.MAX_VALUE), text + "000")
            assertEquals(millis + 1, retryAfterMillis(text + "0001", now, Long.MAX_VALUE), text + "0001")
        }
        assertEquals(2_007L, retryAfterMillis("2.007", now, 90_000))
        assertEquals(500L, retryAfterMillis(".5", now, 90_000))
        assertEquals(2_000L, retryAfterMillis("2.", now, 90_000))
        assertEquals(2_000L, retryAfterMillis("0002", now, 90_000))
        assertNull(retryAfterMillis(".", now, 90_000))
        assertNull(retryAfterMillis("1.2.3", now, 90_000))
        assertEquals(3L, retryAfterSeconds("2.001", now, 3600))
    }

    /**
     * A number past what any type holds is the longest wait, not none: 400 nines, Long.MAX_VALUE seconds and one more,
     * and the cap itself at Long.MAX_VALUE. Before, 400 nines was an infinite double and asked for no wait.
     */
    @Test fun aNumberTooLargeIsTheCapAndNeverNoAnswer() {
        val huge = listOf("9".repeat(400), Long.MAX_VALUE.toString(), "9223372036854775808", "9223372036854775.807",
            "9223372036854775.808", "9223372036854775.8079", "1" + "0".repeat(30) + ".5")
        for (cap in listOf(0L, 1L, 60_000L, Long.MAX_VALUE - 1, Long.MAX_VALUE)) {
            for (text in huge) {
                val got = retryAfterMillis(text, now, cap)
                assertNotNull(got, "$text under $cap")
                kotlin.test.assertTrue(got in 0..cap, "$text under $cap: $got")
            }
        }
        assertEquals(Long.MAX_VALUE, retryAfterMillis("9".repeat(400), now, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, retryAfterMillis("9223372036854775.808", now, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE - 1, retryAfterMillis("9223372036854775.806", now, Long.MAX_VALUE))
        assertEquals(3_600L, retryAfterSeconds("9".repeat(400), now, 3_600))
        assertEquals(Long.MAX_VALUE / 1000 + 1, retryAfterSeconds("9".repeat(400), now, Long.MAX_VALUE))
    }

    /** A day its month does not have was rolled over (11月36日 = 12月6日) by the cookies' lenient reading. */
    @Test fun aDayThatDoesNotExistIsNoAnswer() {
        listOf(
            "Sat, 36 Nov 2001 01:46:47 GMT", "Sun, 31 Sep 2001 01:46:47 GMT", "Thu, 29 Feb 2001 01:46:47 GMT",
            "Thu, 00 Feb 2001 01:46:47 GMT", "Thu, 01 Feb 2001 24:00:00 GMT", "Thu, 01 Feb 2001 23:60:00 GMT",
            "Thu, 01 Feb 2001 23:59:61 GMT", "Sunday, 31-Sep-01 01:46:47 GMT", "Sun Feb 30 01:46:47 2001",
        ).forEach { assertNull(httpDateMillis(it, now), it) }
        assertNotNull(httpDateMillis("Sun, 29 Feb 2004 00:00:00 GMT", now), "a leap day")
        assertNotNull(httpDateMillis("Sun, 30 Sep 2001 00:00:00 GMT", now), "a month's last day")
        assertEquals(
            httpDateMillis("Mon, 31 Dec 2001 23:59:59 GMT", now)!! + 1_000,
            httpDateMillis("Mon, 31 Dec 2001 23:59:60 GMT", now),
            "a leap second is the next second",
        )
        // The cookies keep their lenient reading (as Ktor's): only waits are strict.
        assertEquals(
            httpDateMillis("Thu, 06 Dec 2001 01:46:47 GMT", now),
            "Sat, 36 Nov 2001 01:46:47 GMT".fromHttpToGmtDate().timestamp,
        )
    }

    @Test fun namesAreCaseSensitiveAndTheZoneIsGmt() {
        listOf(
            "sun, 09 Sep 2001 01:46:47 GMT", "Sun, 09 sep 2001 01:46:47 GMT", "Sun, 09 Sep 2001 01:46:47 UTC",
            "Sun, 09 Sep 2001 01:46:47 gmt", "Sunny, 09-Sep-01 01:46:47 GMT", "Sun, 09-Sep-01 01:46:47 GMT",
            "Foo, 09 Sep 2001 01:46:47 GMT", "Sun, 9 Sep 2001 01:46:47 GMT",
        ).forEach { assertNull(httpDateMillis(it, now), it) }
    }

    /** Seeded noise and cut forms never throw. */
    @Test fun noTextThrows() {
        val random = kotlin.random.Random(560)
        val forms = listOf("Sun, 09 Sep 2001 01:46:47 GMT", "Sunday, 09-Sep-01 01:46:47 GMT", "Sun Sep  9 01:46:47 2001")
        repeat(5_000) {
            val base = forms[random.nextInt(forms.size)]
            val chars = base.toCharArray()
            repeat(random.nextInt(1, 4)) { chars[random.nextInt(chars.size)] = (random.nextInt(32, 127)).toChar() }
            val text = String(chars).take(random.nextInt(0, chars.size + 1))
            httpDateMillis(text, now)
            retryAfterMillis(text, now, 90_000)
        }
    }

    @Test fun whatCannotBeReadIsNoAnswer() {
        listOf(null, "", "  ", "-1", "+5", "NaN", "Infinity", "1e3", "soon", "1.2.3", "Sun, 99 Foo 2001").forEach {
            assertNull(retryAfterMillis(it, now, 90_000), "$it")
        }
    }
}
