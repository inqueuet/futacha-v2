package com.valoser.futacha.shared.util

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.format.Padding
import kotlinx.datetime.format.char

/**
 * The date texts the screens show, as kotlinx-datetime formats (Phase 14 stage 4, 11-S6: in place of twelve
 * hand-written `padStart` builders). Each name spells its pattern.
 */
internal object DateText {
    // First: the formats below are built from it while the object initializes.
    private val SLASH_DATE_ONLY = kotlinx.datetime.LocalDate.Format { year(); char('/'); monthNumber(); char('/'); day() }

    /** 2026/03/04 */
    val SLASH_DATE = LocalDateTime.Format { year(); char('/'); monthNumber(); char('/'); day() }

    /** 2026/03/04 05:06 */
    val SLASH_DATE_MINUTE = LocalDateTime.Format { date(SLASH_DATE_ONLY); char(' '); hour(); char(':'); minute() }

    /** 2026/03/04 05:06:07 */
    val SLASH_DATE_SECOND = LocalDateTime.Format { date(SLASH_DATE_ONLY); char(' '); hour(); char(':'); minute(); char(':'); second() }

    /** 2026/03/04 05:00 */
    val SLASH_DATE_HOUR = LocalDateTime.Format { date(SLASH_DATE_ONLY); char(' '); hour(); chars(":00") }

    /** 20260304_050607 */
    val COMPACT_SECOND = LocalDateTime.Format { year(); monthNumber(); day(); char('_'); hour(); minute(); second() }

    /** 05:06 */
    val HOUR_MINUTE = LocalDateTime.Format { hour(); char(':'); minute() }

    /** 3/4 05:06 */
    val SHORT_MONTH_DAY_MINUTE = LocalDateTime.Format {
        monthNumber(Padding.NONE); char('/'); day(Padding.NONE); char(' '); hour(); char(':'); minute()
    }

    /** 3月4日 05:06 */
    val KANJI_MONTH_DAY_MINUTE = LocalDateTime.Format {
        monthNumber(Padding.NONE); char('月'); day(Padding.NONE); chars("日 "); hour(); char(':'); minute()
    }
}
