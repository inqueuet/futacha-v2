package com.valoser.futacha.shared.state

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DamagedPreferencesRecoveryTest {
    private val lockHash = buildAppLockPasswordHash("1234", salt = "0123456789abcdef0123456789abcdef")

    private fun varint(value: Int): ByteArray {
        val out = mutableListOf<Byte>()
        var remaining = value
        while (remaining >= 0x80) {
            out += ((remaining and 0x7f) or 0x80).toByte()
            remaining = remaining ushr 7
        }
        out += remaining.toByte()
        return out.toByteArray()
    }

    private fun field(tag: Int, payload: ByteArray) = byteArrayOf(tag.toByte()) + varint(payload.size) + payload

    private fun entry(key: String, value: ByteArray) =
        field(0x0A, field(0x0A, key.encodeToByteArray()) + field(0x12, value))

    private fun stringEntry(key: String, value: String) = entry(key, field(0x2A, value.encodeToByteArray()))

    private fun boolEntry(key: String, value: Boolean) = entry(key, byteArrayOf(0x08, if (value) 1 else 0))

    private fun string(recovery: DamagedPreferencesRecovery, key: String) =
        (recovery.values[key] as? RecoveredPreference.StringValue)?.value

    @Test
    fun intactEntriesAroundADamagedRegionAreAllRecovered() {
        val bytes = stringEntry("boards_json", "[\"板\"]") +
            byteArrayOf(0x7F, 0xFF.toByte(), 0x03, 0x99.toByte()) +
            stringEntry("ng_words_json", "[\"NG\"]") +
            boolEntry("privacy_filter_enabled", true) +
            stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, lockHash)
        val recovery = recoverDamagedPreferences(bytes)
        assertEquals("[\"板\"]", string(recovery, "boards_json"))
        assertEquals("[\"NG\"]", string(recovery, "ng_words_json"))
        assertEquals(RecoveredPreference.BooleanValue(true), recovery.values["privacy_filter_enabled"])
        assertEquals(lockHash, string(recovery, APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY))
        assertFalse(recovery.appLockPasswordLost)
    }

    @Test
    fun truncatedTailKeepsEveryCompleteEntry() {
        val complete = stringEntry("boards_json", "[]") + stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, lockHash)
        val tail = stringEntry("history_json", "[1,2,3]")
        val recovery = recoverDamagedPreferences(complete + tail.copyOf(tail.size - 3))
        assertEquals("[]", string(recovery, "boards_json"))
        assertEquals(lockHash, string(recovery, APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY))
        assertFalse("history_json" in recovery.values)
    }

    @Test
    fun aLockHashWhoseEntryFramingIsBrokenIsSalvagedFromItsText() {
        val lockEntry = stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, lockHash)
        // Claim far more bytes than the file holds, as a damaged length would.
        lockEntry[1] = 0x7F
        val bytes = stringEntry("boards_json", "[]") + lockEntry + stringEntry("ng_words_json", "[]")
        val recovery = recoverDamagedPreferences(bytes)
        assertEquals(lockHash, string(recovery, APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY))
        assertFalse(recovery.appLockPasswordLost)
        assertEquals("[]", string(recovery, "boards_json"))
    }

    @Test
    fun anUnrecoverableLockPasswordIsReported() {
        val damagedHash = lockHash.replace("sha256-v1:", "sha256-v1;")
        val recovery = recoverDamagedPreferences(
            stringEntry("boards_json", "[]") + stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, damagedHash)
        )
        assertTrue(recovery.appLockPasswordLost)

        val keyOnly = recoverDamagedPreferences(
            stringEntry("boards_json", "[]") + byteArrayOf(0x0A, 0x7F) + APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY.encodeToByteArray()
        )
        assertTrue(keyOnly.appLockPasswordLost)
    }

    @Test
    fun aTurnedOffLockIsNotReportedAsLost() {
        val recovery = recoverDamagedPreferences(
            stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, "") + byteArrayOf(0xFF.toByte(), 0xFF.toByte())
        )
        assertEquals("", string(recovery, APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY))
        assertFalse(recovery.appLockPasswordLost)
        assertFalse(recoverDamagedPreferences(byteArrayOf(0xFF.toByte(), 0x01)).appLockPasswordLost)
    }

    @Test
    fun invalidUtf8EntriesAreSkippedWithoutDroppingTheRest() {
        val broken = entry("bad", field(0x2A, byteArrayOf(0xC3.toByte(), 0x28)))
        val recovery = recoverDamagedPreferences(broken + stringEntry("boards_json", "[]"))
        assertFalse("bad" in recovery.values)
        assertEquals("[]", string(recovery, "boards_json"))
    }

    @Test
    fun aReleasedLegacyHashIsSalvagedVerbatim() {
        val released =
            "sha256-v1:0123456789abcdef0123456789abcdef:f2cf210a9bf13ca5830ad8a3b2a6790fff9870ab6454e2885e8a02d2cdb34b3d"
        val lockEntry = stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, released)
        lockEntry[1] = 0x7F
        val recovery = recoverDamagedPreferences(stringEntry("boards_json", "[]") + lockEntry)
        assertEquals(released, string(recovery, APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY))
        assertFalse(recovery.appLockPasswordLost)
    }

    private val pbkdf2Hash =
        "pbkdf2-v1:100000:0123456789abcdef0123456789abcdef:126078ca03ba9a1bc3c652c8bcdc6c0b551669b2e35d4ce7811549755559d7b9"

    @Test
    fun aPbkdf2HashIsRecoveredAndSalvaged() {
        val intact = recoverDamagedPreferences(
            stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, pbkdf2Hash) + byteArrayOf(0x7F, 0xFF.toByte())
        )
        assertEquals(pbkdf2Hash, string(intact, APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY))
        assertFalse(intact.appLockPasswordLost)

        val lockEntry = stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, pbkdf2Hash)
        lockEntry[1] = 0x7F
        val salvaged = recoverDamagedPreferences(stringEntry("boards_json", "[]") + lockEntry)
        assertEquals(pbkdf2Hash, string(salvaged, APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY))
        assertFalse(salvaged.appLockPasswordLost)
    }

    @Test
    fun anUnrecoverablePbkdf2HashIsReported() {
        val damaged = pbkdf2Hash.replace(":100000:", ":1000x0:")
        val recovery = recoverDamagedPreferences(stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, damaged))
        assertTrue(recovery.appLockPasswordLost)
        assertTrue(recoverDamagedPreferences(byteArrayOf(0x0A, 0x7F) + "xx pbkdf2-v1:broken".encodeToByteArray()).appLockPasswordLost)
    }

    @Test
    fun noticeMentionsALostLockAndTheBackupFile() {
        val message = buildSettingsRecoveryNoticeMessage(3, appLockPasswordLost = true, backupFileName = "x.corrupt-1")
        assertTrue("アプリロック" in message)
        assertTrue("x.corrupt-1" in message)
        assertFalse("アプリロック" in buildSettingsRecoveryNoticeMessage(3, appLockPasswordLost = false, backupFileName = null))
    }

    @Test
    fun theBiometricFlagIsDroppedWhenNoUsableLockHashIsRecovered() {
        val biometric = boolEntry(APP_LOCK_BIOMETRIC_ENABLED_PREFERENCE_KEY, true)
        val kept = recoverDamagedPreferences(biometric + stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, lockHash))
        assertEquals(RecoveredPreference.BooleanValue(true), kept.values[APP_LOCK_BIOMETRIC_ENABLED_PREFERENCE_KEY])
        val damagedHash = lockHash.replace("sha256-v1:", "sha256-v1;")
        for (bytes in listOf(
            biometric + stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, damagedHash),
            biometric + stringEntry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, ""),
            biometric + stringEntry("boards_json", "[]")
        )) {
            assertFalse(APP_LOCK_BIOMETRIC_ENABLED_PREFERENCE_KEY in recoverDamagedPreferences(bytes).values)
        }
    }

    /** Millions of small entries (24 MB): the recovery stops at its budget instead of filling the heap at start-up. */
    @Test
    fun aFileOfMillionsOfEntriesStopsAtTheBudget() {
        val n = 1_600_000
        val raw = ByteArray(n * 15 + 1)
        for (i in 0 until n) {
            val at = i * 15
            raw[at] = 10; raw[at + 1] = 13; raw[at + 2] = 10; raw[at + 3] = 7
            var v = i
            for (j in 0 until 7) { raw[at + 4 + j] = ('0' + v % 10).code.toByte(); v /= 10 }
            raw[at + 11] = 18; raw[at + 12] = 2; raw[at + 13] = 8; raw[at + 14] = 1
        }
        raw[raw.size - 1] = 10
        val before = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        val recovered = recoverDamagedPreferences(raw)
        val grown = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } - before
        assertTrue(recovered.stoppedAtBudget)
        assertTrue(recovered.values.size <= 20_000, "${recovered.values.size}")
        assertTrue(grown < 192L * 1024 * 1024, "grew by $grown bytes")
    }

    /**
     * One entry holding a string set of 1.9 million short items (11 MB, 7.6 million characters): it is one key, and its
     * characters alone stayed under the old check, which ran only after the whole set was in memory. The set is charged
     * item by item as it is read, so the recovery stops at its budget, drops the set whole and keeps the entry before it.
     */
    @Test
    fun aSetOfMillionsOfItemsInOneEntryStopsAtTheBudget() {
        val n = 1_900_000
        val items = java.io.ByteArrayOutputStream(n * 6)
        for (i in 0 until n) {
            items.write(10); items.write(4)
            for (j in 0 until 4) items.write(33 + ((i ushr (6 * j)) and 63))
        }
        val set = field(0x32, items.toByteArray())
        val raw = byteArrayOf(0) + stringEntry("kept", "v") + entry("big", set)
        val before = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        val recovered = recoverDamagedPreferences(raw)
        val grown = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } - before
        assertTrue(recovered.stoppedAtBudget, "the recovery stops at its budget")
        assertEquals("v", string(recovered, "kept"))
        assertTrue("big" !in recovered.values, "the set that does not fit is not taken")
        assertTrue(grown < 192L * 1024 * 1024, "grew by $grown bytes")
    }

    /** A hash in a file far bigger than a window is still found (it is read from where it starts). */
    @Test
    fun theLockHashIsFoundInABigDamagedFile() {
        val hash = "sha256-v1:" + "a".repeat(16) + ":" + "b".repeat(64)
        val raw = ByteArray(4_000_000) { 0x7f } + hash.encodeToByteArray() + ByteArray(10) { 0x7f }
        assertEquals(hash, (recoverDamagedPreferences(raw).values[APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY]
            as? RecoveredPreference.StringValue)?.value)
    }
}
