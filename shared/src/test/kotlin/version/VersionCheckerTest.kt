package com.valoser.futacha.shared.version

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VersionCheckerTest {
    @Test
    fun updateStaleness_usesCompletedDaysAndClampsFutureDates() {
        val day = 86_400_000L
        assertEquals(0, calculateUpdateStalenessDays(10 * day, 9 * day))
        assertEquals(0, calculateUpdateStalenessDays(10 * day, 10 * day + day - 1))
        assertEquals(1, calculateUpdateStalenessDays(10 * day, 11 * day))
        assertEquals(7, calculateUpdateStalenessDays(10 * day, 17 * day))
    }

    @Test
    fun buildUpdateMessage_onlyShowsVersionAvailability() {
        val message = buildUpdateMessage(
            current = "1.0.0",
            latest = "1.1.0",
            releaseName = "Release **1.1.0**",
            releaseBody = "- [改善](https://example.com)しました\n\n> 引用"
        )

        assertTrue(message.contains("現在: v1.0.0"))
        assertTrue(message.contains("最新: v1.1.0"))
        assertTrue(message.contains("新しいバージョンがあります"))
        assertTrue(!message.contains("Release"))
        assertTrue(!message.contains("改善"))
    }

    @Test
    fun isNewerVersion_comparesLargeNumericPreReleaseIdentifiersWithoutOverflow() {
        assertTrue(
            isNewerVersion(
                currentVersion = "1.0.0-999999999999999999999999999999",
                latestVersion = "1.0.0-1000000000000000000000000000000"
            )
        )
        assertFalse(
            isNewerVersion(
                currentVersion = "1.0.0-1000000000000000000000000000000",
                latestVersion = "1.0.0-999999999999999999999999999999"
            )
        )
    }

    /** A segment too large for an Int was read as 0: 1.1 looked newer than 1.2147483648. */
    @Test
    fun isNewerVersion_comparesSegmentsPastIntInBothDirections() {
        assertFalse(isNewerVersion("1.2147483648", "1.1"))
        assertTrue(isNewerVersion("1.1", "1.2147483648"))
        assertTrue(isNewerVersion("1.2147483647", "1.2147483648"))
        assertFalse(isNewerVersion("99999999999999999999.0.0", "2.0.0"))
        assertTrue(isNewerVersion("2.0.0", "99999999999999999999.0.0"))
        assertTrue(isNewerVersion("1.0.99999999999999999999", "1.0.100000000000000000000"))
        // Leading zeros and a left-out segment are both 0, never a failure to read.
        assertFalse(isNewerVersion("1.0", "1.0.0"))
        assertFalse(isNewerVersion("1", "1.00.000"))
        assertTrue(isNewerVersion("1", "1.0.1"))
    }

    /** A segment that is not digits is no version (never read as 0), ASCII digits only. */
    @Test
    fun isNewerVersion_refusesSegmentsThatAreNotDigits() {
        listOf("1.x.0", "1..0", "1.\u0661.0", "\uFF11.0.0", "1.0.0-\u0430lpha", "1.0.0-\u0661").forEach {
            assertFalse(isNewerVersion("0.0.1", it), it)
            assertFalse(isNewerVersion(it, "99.0.0"), it)
        }
    }

    @Test
    fun isNewerVersion_rejectsMalformedPreReleaseIdentifiers() {
        assertFalse(isNewerVersion("1.0.0", "1.0.0-"))
        assertFalse(isNewerVersion("1.0.0", "1.0.0-alpha..1"))
        assertFalse(isNewerVersion("1.0.0", "1.0.0-alpha_1"))
        assertFalse(isNewerVersion("1.0.0", "1.0.0.1"))
    }

    @Test
    fun isNewerVersion_ignoresHyphensInsideBuildMetadata() {
        assertFalse(isNewerVersion("1.0.0", "1.0.0+build-999"))
        assertTrue(isNewerVersion("1.0.0+local-1", "1.0.1+build-1"))
    }

    @Test
    fun isOsVersionAtLeast_comparesDottedNumericVersions() {
        assertEquals(true, isOsVersionAtLeast("18.2", "18.2"))
        assertEquals(true, isOsVersionAtLeast("18.2.1", "18.2"))
        assertEquals(true, isOsVersionAtLeast("26.0", "18.2"))
        assertEquals(false, isOsVersionAtLeast("18.1.9", "18.2"))
        assertEquals(false, isOsVersionAtLeast("17", "17.0.1"))
        assertEquals(null, isOsVersionAtLeast("18.2", null))
        assertEquals(null, isOsVersionAtLeast("18.2", "abc"))
        assertEquals(null, isOsVersionAtLeast("", "18.2"))
    }
}
