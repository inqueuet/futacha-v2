package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The cache server's health record (answering, check time, date, message, and the server they speak for) has one owner,
 * `ToshiakiCacheServer.kt`: it decides when a check is due (never while the switch is off, at once for another server),
 * asks, and stores the five values in one change only while the switch and the address are those asked under; and it
 * is the one reader of "answering" (only for the server in use now). としあき(仮) and ふたちゃ each kept a copy: one wrote
 * the values one by one, neither looked at the address, and としあき(仮)'s checked with the switch off.
 */
class CacheHealthOwnerArchitectureTest {
    @Test fun onlyThePartReadsOrWritesTheHealthRecordAndAsksTheServer() {
        val users = ProductionCode.files.filter { file -> uses(blankCommentsAndStrings(file.text)) }.map { it.nameWithExtension }.toSet()
        assertEquals(setOf("ToshiakiCacheServer.kt"), users)
    }

    @Test fun theCheckFindsTheEarlierForm() {
        // The earlier copies, each in a screen file.
        assertEquals(true, uses("""store.savePreference(TOSHIAKI_CACHE_AVAILABLE_KEY, if (result.available) "ON" else "OFF")"""))
        assertEquals(true, uses("""serverAvailable = preferences[TOSHIAKI_CACHE_AVAILABLE_KEY] == "ON","""))
        assertEquals(true, uses("""val result = probeCompatCacheServer(client, url, now)"""))
        assertEquals(true, uses("""if (shouldProbeCompatCacheServer(now, date, available, time)) {"""))
        assertEquals(false, uses("""val check = toshiakiCacheHealthCheckDue(preferences, now) ?: return"""))
    }

    private fun uses(code: String): Boolean = OWNED.containsMatchIn(code)

    private val OWNED = Regex(
        """\b(TOSHIAKI_CACHE_AVAILABLE_KEY|TOSHIAKI_CACHE_CHECK_TIME_KEY|TOSHIAKI_CACHE_STATUS_DATE_KEY|TOSHIAKI_CACHE_STATUS_URL_KEY|probeCompatCacheServer|shouldProbeCompatCacheServer)\b"""
    )
}
