package com.valoser.futacha.shared.state

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppLockPbkdf2SupportTest {
    private fun salt(hex: String) = ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val saltA = salt("0123456789abcdef0123456789abcdef")

    // Expected values computed outside the app with Python's hashlib.pbkdf2_hmac("sha256", utf8, salt, n).
    private val known1234 =
        "pbkdf2-v1:100000:0123456789abcdef0123456789abcdef:126078ca03ba9a1bc3c652c8bcdc6c0b551669b2e35d4ce7811549755559d7b9"
    private val knownJapanese =
        "pbkdf2-v1:120000:00112233445566778899aabbccddeeff:9e7eb1c5fabac8f886ef7d8bae94df581b598f185638ab90ca8e13ee4d381376"

    @Test
    fun buildsTheKnownValues() {
        assertEquals(known1234, buildPbkdf2AppLockPasswordHash("1234", 100_000, saltA))
        assertEquals(
            knownJapanese,
            buildPbkdf2AppLockPasswordHash("ひみつのあいことば", 120_000, salt("00112233445566778899aabbccddeeff"))
        )
    }

    @Test
    fun verifiesOnlyTheRightPassword() {
        assertTrue(verifyPbkdf2AppLockPassword("1234", known1234))
        assertFalse(verifyPbkdf2AppLockPassword("1235", known1234))
        assertTrue(verifyPbkdf2AppLockPassword("ひみつのあいことば", knownJapanese))
        assertFalse(verifyPbkdf2AppLockPassword("ひみつのあいことは", knownJapanese))
        assertFalse(verifyPbkdf2AppLockPassword("123", known1234))
    }

    @Test
    fun iterationsAndSaltChangeTheHash() {
        val other = buildPbkdf2AppLockPasswordHash("1234", 100_001, saltA)
        assertTrue(other.endsWith("9a03b028b4b0d01d27bd7bd8595a3b32001ee87f0f24ab351a54e6b3cc24977b"))
        val otherSalt = buildPbkdf2AppLockPasswordHash("1234", 100_000, salt("0123456789abcdef0123456789abcdee"))
        assertTrue(otherSalt.endsWith("f8c9985cf4839894672778932f77ff933ada4810a57b8af31b838c6ab7017d5a"))
        assertNotEquals(buildPbkdf2AppLockPasswordHash("1234", 100_000), buildPbkdf2AppLockPasswordHash("1234", 100_000))
    }

    @Test
    fun theLongestHashFitsTheStoredLimit() {
        // 7-digit iteration counts add one character to the 6-digit known value.
        assertEquals(114, known1234.length)
        assertTrue(known1234.length + 1 <= 128)
    }

    @Test
    fun malformedHashesAreRejected() {
        val (prefix, iterations, saltHex, hash) = known1234.split(':')
        listOf(
            "$prefix:99999:$saltHex:$hash",
            "$prefix:2000001:$saltHex:$hash",
            "$prefix:0100000:$saltHex:$hash",
            "$prefix:1e5:$saltHex:$hash",
            "$prefix::$saltHex:$hash",
            "$prefix:$iterations:${saltHex.dropLast(2)}:$hash",
            "$prefix:$iterations:${saltHex.uppercase()}:$hash",
            "$prefix:$iterations:$saltHex:${hash}00",
            "$prefix:$iterations:$saltHex:${hash.dropLast(1)}g",
            "$prefix:$iterations:$saltHex",
            "$known1234:x",
            "pbkdf2-v2:$iterations:$saltHex:$hash"
        ).forEach { broken ->
            assertNull(parsePbkdf2AppLockHash(broken), broken)
            assertFalse(verifyPbkdf2AppLockPassword("1234", broken), broken)
        }
    }

    @Test
    fun iterationCountScalesToTheTargetAndIsClamped() {
        // 20,000 iterations in 10 ms -> 400,000 for 200 ms.
        assertEquals(400_000, appLockPbkdf2IterationsFor(20_000, 10_000_000L))
        assertEquals(APP_LOCK_PBKDF2_MIN_ITERATIONS, appLockPbkdf2IterationsFor(20_000, 1_000_000_000L))
        assertEquals(APP_LOCK_PBKDF2_MAX_ITERATIONS, appLockPbkdf2IterationsFor(20_000, 1_000L))
        assertEquals(APP_LOCK_PBKDF2_MAX_ITERATIONS, appLockPbkdf2IterationsFor(20_000, 0L))
        assertEquals(0, appLockPbkdf2IterationsFor(20_000, 7_777_777L) % 1_000)
    }

    @Test
    fun measuredIterationsAreInRangeAndRemembered() = kotlinx.coroutines.runBlocking {
        val first = appLockPbkdf2Iterations()
        assertTrue(first in APP_LOCK_PBKDF2_MIN_ITERATIONS..APP_LOCK_PBKDF2_MAX_ITERATIONS)
        assertEquals(first, appLockPbkdf2Iterations())
        val hash = buildAppLockPasswordHashMeasured("1234")
        assertTrue(hash.startsWith("pbkdf2-v1:$first:"))
        assertTrue(verifyAppLockPassword("1234", hash))
    }
}
