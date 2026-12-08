package com.valoser.futacha

/**
 * "後で" on the downloaded-update dialog: it is not shown again in this process for [SNOOZE_MILLIS].
 * Kept in memory only, so the next app start offers the update again.
 */
internal object UpdateDialogSnooze {
    const val SNOOZE_MILLIS = 6 * 60 * 60 * 1000L

    @Volatile
    private var snoozedUntilElapsedMillis = Long.MIN_VALUE

    fun snooze(nowElapsedMillis: Long) {
        snoozedUntilElapsedMillis = nowElapsedMillis + SNOOZE_MILLIS
    }

    fun isSnoozed(nowElapsedMillis: Long): Boolean = nowElapsedMillis < snoozedUntilElapsedMillis

    internal fun resetForTest() {
        snoozedUntilElapsedMillis = Long.MIN_VALUE
    }
}
