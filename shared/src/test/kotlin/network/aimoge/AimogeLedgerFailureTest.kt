package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.NetworkException
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class AimogeLedgerFailureTest {
    private class Store(var text: String? = null) : AimogeSecretStorage {
        var unreadable = false
        var unwritable = false
        var writes = 0
        override fun read(): String? { check(!unreadable); return text }
        override fun write(value: String) { check(!unwritable); writes++; text = value }
    }

    @Test fun unreadableLedgerNeverReplacesTheSecretOrPendingRequest() = runTest {
        val store = Store()
        val ledger = AimogeRequestLedger(store) { 1L }
        val key = ledger.keyOf("post")
        ledger.put(AimogeLedgerEntry(key, "request-id", "reply:uuid", 1, unconfirmed = true))
        val original = store.text
        val writes = store.writes
        store.unreadable = true
        assertFailsWith<NetworkException> { ledger.keyOf("post") }
        assertEquals(original, store.text)
        assertEquals(writes, store.writes)
        store.unreadable = false
        assertEquals(key, ledger.keyOf("post"))
        assertEquals("request-id", ledger.unconfirmedFor("reply:uuid")?.requestId)
    }

    @Test fun malformedLedgerIsNotTreatedAsANewInstall() = runTest {
        val store = Store("broken-json")
        assertFailsWith<NetworkException> { AimogeRequestLedger(store).keyOf("post") }
        assertEquals("broken-json", store.text)
        assertEquals(0, store.writes)
    }

    @Test fun failedWriteRetainsThePreviousDurableRequest() = runTest {
        val store = Store()
        val ledger = AimogeRequestLedger(store) { 1L }
        val key = ledger.keyOf("post")
        ledger.put(AimogeLedgerEntry(key, "request-id", "reply:uuid", 1))
        store.unwritable = true
        assertFailsWith<NetworkException> { ledger.remove(key) }
        assertEquals("request-id", ledger.find(key)?.requestId)
    }

    // Audit 48: put made the JSON text to measure it and then made it again to save it.
    @Test fun aPutMakesTheRecordTextOnce() = runTest {
        val store = Store()
        var encodings = 0
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val ledger = AimogeRequestLedger(store) { 1L }
        ledger.encode = { encodings++; json.encodeToString(AimogeLedgerState.serializer(), it) }
        ledger.keyOf("secret")
        encodings = 0
        assertTrue(ledger.put(AimogeLedgerEntry("k", "id", "reply:uuid", 1, unconfirmed = true)))
        assertEquals(1, encodings)
        assertEquals(1, AimogeRequestLedger(store) { 1L }.size())
    }

    @Test fun byteBudgetNeverEvictsAnUnconfirmedPost() = runTest {
        val store = Store()
        val ledger = AimogeRequestLedger(store) { 1L }
        ledger.keyOf("secret")
        val first = AimogeLedgerEntry("first", "one", "reply:uuid", 1, unconfirmed = true, sent = "x".repeat(180_000))
        assertTrue(ledger.put(first))
        val original = store.text
        assertFalse(ledger.put(first.copy(key = "second", requestId = "two")))
        assertEquals(original, store.text)
        assertEquals("one", ledger.find("first")?.requestId)
    }

    /** Audit 41: a clock moved back must not make an unconfirmed requestId vanish (a resend would get a new id). */
    @Test fun clockMovedBackKeepsTheUnconfirmedRequestId() = runTest {
        val store = Store()
        var now = 20_000L
        val ledger = AimogeRequestLedger(store) { now }
        val key = ledger.keyOf("post")
        ledger.put(AimogeLedgerEntry(key, "request-id", "reply:uuid", 20_000L, unconfirmed = true))
        now = 19_999L
        assertEquals("request-id", ledger.find(key)?.requestId)
        ledger.put(AimogeLedgerEntry("other", "other-id", "reply:other", 19_999L))
        now = 20_000L
        assertEquals("request-id", ledger.find(key)?.requestId)
        // It still ages out 24 hours later.
        now = 19_999L + AIMOGE_LEDGER_LIFETIME_MILLIS + 1
        assertNull(ledger.find(key))
    }

    // Audit 89: the record of an uploaded attachment id was put without looking at the result.
    @Test fun everyRecordOfAnUploadedAttachmentIsChecked() {
        val write = java.io.File("src/main/kotlin/network/aimoge/AimogeWrite.kt").readText()
        assertEquals(0, Regex("""^\s*ledger\.put\(entry\)\s*$""", RegexOption.MULTILINE).findAll(write).count())
        assertEquals(3, Regex("""if \(!ledger\.put\(entry\)\) return@withSendLock AimogeWriteOutcome\.Refused""").findAll(write).count(), "the pre-send record and both upload records")
    }

    // Audit 92: a 51st target to confirm silently dropped the oldest, whose next send then asked nothing.
    @Test fun aFullConfirmListKeepsItsTargetsAndConfirmsEveryOtherForADay() = runTest {
        var now = 1_000L
        val ledger = AimogeRequestLedger(Store()) { now }
        ledger.keyOf("secret")
        repeat(AIMOGE_CONFIRM_TARGETS_MAX) { ledger.setConfirm("reply:$it", true) }
        assertFalse(ledger.needsConfirm("reply:other"))
        ledger.resolve("missing", confirmTarget = "reply:new")
        assertTrue(ledger.needsConfirm("reply:0"), "the oldest is kept")
        assertTrue(ledger.needsConfirm("reply:new"))
        assertTrue(ledger.needsConfirm("reply:other"))
        now += 24 * 60 * 60 * 1000L + 1
        assertTrue(ledger.needsConfirm("reply:0"))
        assertFalse(ledger.needsConfirm("reply:other"))
    }
}
