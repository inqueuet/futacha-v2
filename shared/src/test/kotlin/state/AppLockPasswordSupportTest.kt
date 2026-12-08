package com.valoser.futacha.shared.state

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AppLockPasswordSupportTest {
    // Hashes written by the released builds. They must keep unlocking after any hash change.
    private val storedLegacyHash =
        "sha256-v1:0123456789abcdef0123456789abcdef:f2cf210a9bf13ca5830ad8a3b2a6790fff9870ab6454e2885e8a02d2cdb34b3d"
    private val storedLegacyJapaneseHash =
        "sha256-v1:00112233445566778899aabbccddeeff:79e518d3e573a7007d61df211117f13ca250118087c44730fb2449d00f514577"

    @Test
    fun releasedLegacyHashesStillVerify() {
        assertTrue(verifyAppLockPassword("1234", storedLegacyHash))
        assertFalse(verifyAppLockPassword("12345", storedLegacyHash))
        assertFalse(verifyAppLockPassword("1235", storedLegacyHash))
        assertTrue(verifyAppLockPassword("ひみつのあいことば", storedLegacyJapaneseHash))
        assertFalse(verifyAppLockPassword("ひみつのあいことは", storedLegacyJapaneseHash))
        assertEquals(storedLegacyHash, sanitizeAppLockPasswordHash(storedLegacyHash))
        assertEquals(storedLegacyHash, sanitizeAppLockPasswordHash("  $storedLegacyHash\n"))
    }

    @Test
    fun handWrittenSha256MatchesTheJdkDigest() {
        val random = java.util.Random(9_5L)
        repeat(300) { round ->
            val salt = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            val length = 4 + random.nextInt(if (round % 10 == 0) 253 else 60)
            val password = buildString { repeat(length) { append((0x20 + random.nextInt(0x3000)).toChar()) } }
                .filterNot { it.isSurrogate() }
                .padEnd(4, 'x')
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest("$salt:$password".encodeToByteArray())
                .joinToString("") { "%02x".format(it) }
            assertTrue(verifyAppLockPassword(password, "sha256-v1:$salt:$digest"), "round $round")
        }
    }

    @Test
    fun pbkdf2HashesAreAcceptedAndVerified() {
        val stored =
            "pbkdf2-v1:100000:0123456789abcdef0123456789abcdef:126078ca03ba9a1bc3c652c8bcdc6c0b551669b2e35d4ce7811549755559d7b9"
        assertEquals(stored, sanitizeAppLockPasswordHash(" $stored "))
        assertTrue(verifyAppLockPassword("1234", stored))
        assertFalse(verifyAppLockPassword("1235", stored))
        assertEquals(null, sanitizeAppLockPasswordHash(stored.replace(":100000:", ":99999:")))
        assertEquals(null, sanitizeAppLockPasswordHash(stored.replace(":100000:", ":abc:")))
        assertEquals(null, sanitizeAppLockPasswordHash(stored.dropLast(2)))
        assertEquals(null, sanitizeAppLockPasswordHash(stored + "ab"))
    }

    @Test
    fun malformedLegacyHashesAreRejected() {
        assertEquals(null, sanitizeAppLockPasswordHash(storedLegacyHash.replace("sha256-v1:", "sha256-v2:")))
        assertEquals(null, sanitizeAppLockPasswordHash("$storedLegacyHash:extra"))
        assertEquals(null, sanitizeAppLockPasswordHash("sha256-v1:${storedLegacyHash.substringAfterLast(':')}"))
        assertFalse(verifyAppLockPassword("1234", storedLegacyHash.dropLast(1)))
        assertFalse(verifyAppLockPassword("1234", "sha256-v1::${storedLegacyHash.substringAfterLast(':')}"))
        assertFalse(verifyAppLockPassword("1234", storedLegacyHash.dropLast(1) + "e"))
    }
    @Test
    fun buildsStableSaltedHash() {
        assertEquals(
            "sha256-v1:salt:291e247d155354e48fec2b579637782446821935fc96a5a08a0b7885179c408b",
            buildAppLockPasswordHash("password", salt = "salt")
        )
    }

    @Test
    fun verifiesPasswordAgainstStoredHash() {
        val hash = buildAppLockPasswordHash("secret", salt = "fixed")

        assertTrue(verifyAppLockPassword("secret", hash))
        assertFalse(verifyAppLockPassword("wrong", hash))
    }

    @Test
    fun rejectsInvalidOrBlankStoredHash() {
        assertEquals(null, sanitizeAppLockPasswordHash(""))
        assertEquals(null, sanitizeAppLockPasswordHash("legacy:plain"))
        assertFalse(verifyAppLockPassword("secret", null))
    }

    @Test
    fun validatesMinimumPasswordLength() {
        assertFalse(isValidAppLockPassword("123"))
        assertTrue(isValidAppLockPassword("1234"))
        assertFalse(isValidAppLockPassword("x".repeat(257)))
        assertFalse(verifyAppLockPassword("x".repeat(257), "sha256-v1:salt:${"a".repeat(64)}"))
        assertEquals(null, sanitizeAppLockPasswordHash("x".repeat(129)))
    }

    @Test
    fun secureRandomRejectsInvalidByteCounts() {
        assertFailsWith<IllegalArgumentException> {
            generateAppLockRandomBytes(0)
        }
    }
}
