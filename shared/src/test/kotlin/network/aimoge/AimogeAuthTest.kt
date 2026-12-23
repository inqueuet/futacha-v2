package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class MemorySecrets : AimogeSecretStorage {
    var value: String? = null
    override fun read() = value
    override fun write(value: String) { this.value = value }
}

/** A store whose read or write can fail, like a locked Keychain or a broken file. */
private class FlakySecrets : AimogeSecretStorage {
    var value: String? = null
    var readFails = false
    var writeFails = false
    override fun read(): String? { if (readFails) throw IllegalStateException("locked"); return value }
    override fun write(value: String) { if (writeFails) throw IllegalStateException("disk"); this.value = value }
}

class AimogeAuthTest {
    private var now = 1_800_000_000_000L
    private val requests = mutableListOf<FakeRequest>()
    private val bodies = mutableListOf<String>()
    private var startStatus = 201
    private var errorCode = "RATE"
    private var exchangeStatus = 201
    private var revokeStatus = 204
    private var revokeThrows = false
    private val credentialValue = "C".repeat(52)

    /** A path whose answer waits for [heldRelease]; [heldReached] is completed when its request arrived. */
    @Volatile private var heldPath: String? = null
    private var heldReached = kotlinx.coroutines.CompletableDeferred<Unit>()
    private var heldRelease = kotlinx.coroutines.CompletableDeferred<Unit>()

    private fun client() = FakeHttp(HttpStack.OkHttp) { request ->
        if (request.encodedPath == heldPath) { heldReached.complete(Unit); heldRelease.await() }
        requests += request
        bodies += request.bodyText
        val json = mapOf("Content-Type" to "application/json")
        when (request.encodedPath) {
            "/app-authorizations" -> if (startStatus == 201) respond(
                """{"id":"0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f","expiresAt":"2027-01-15T08:10:00Z","authorizationUrl":"https://nijiurachan.net/b/aimg/app-auth?requestId=r1"}""",
                startStatus, json
            ) else respond("""{"error":{"code":"$errorCode","message":"x"}}""", startStatus, json)
            "/app-credentials" -> if (exchangeStatus == 201) respond(
                """{"credential":"$credentialValue","credentialId":"0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e01","expiresAt":"2027-02-05T08:00:00Z"}""",
                exchangeStatus, json
            ) else respond("""{"error":{"code":"AUTHORIZATION_CONSUMED"}}""", exchangeStatus, json)
            "/app-credentials/current" -> if (revokeThrows) throw RuntimeException("socket to api.nijiurachan.net failed") else respond("", revokeStatus)
            else -> respond("", 404)
        }
    }

    private fun auth(storage: MemorySecrets? = MemorySecrets(), persist: Boolean = true) =
        AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = persist, nowMillis = { now })

    private fun stateOf(url: String) = com.valoser.futacha.shared.network.url.Url(url).parameters["state"]
    private fun returnUrl(state: String, code: String = "A".repeat(43)) = "$AIMOGE_REDIRECT_URI?state=$state&code=$code"

    private suspend fun beginAndState(auth: AimogeAuth, storage: MemorySecrets?): String {
        val open = auth.begin("aimg")
        assertIs<AimogeBeginResult.Open>(open)
        val startBody = bodies.last()
        return Regex("\"state\":\"([^\"]+)\"").find(startBody)!!.groupValues[1]
    }

    @Test fun pkceIsS256AndTheStartBodyHasOnlyTheSpecFields() = runTest {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", aimogeCodeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val v = newAimogeCodeVerifier()
        assertTrue(Regex("^[A-Za-z0-9_-]{43,128}$").matches(v))
        assertTrue(Regex("^[A-Za-z0-9_-]{32,128}$").matches(newAimogeState()))
        val storage = MemorySecrets()
        val a = auth(storage)
        beginAndState(a, storage)
        val body = bodies.last()
        assertFalse("clientId" in body, "the spec body is additionalProperties:false")
        assertTrue("\"installationId\"" in body)
        assertTrue("\"redirectUri\":\"com.valoser.futacha://auth/callback\"" in body)
        assertTrue("\"codeChallengeMethod\":\"S256\"" in body)
        assertEquals("aimg", requests.last().header("X-Board-Key"))
        assertNull(requests.last().header("x-aimg-token"))
        assertNull(requests.last().header("x-aimg-delete-key"))
        assertTrue(a.hasPersistedPending())
    }

    @Test fun aReturnIsExchangedOnceAndASecondDeliveryIsIgnored() = runTest {
        val storage = MemorySecrets()
        val a = auth(storage)
        val state = beginAndState(a, storage)
        assertEquals(AimogeReturnResult.Approved, a.handleReturn(returnUrl(state)))
        assertEquals(AimogeReturnResult.Ignored, a.handleReturn(returnUrl(state)))
        assertEquals(1, requests.count { it.encodedPath == "/app-credentials" })
        assertFalse(a.hasPersistedPending())
        assertTrue(a.status.value.approved)
        assertEquals(credentialValue, a.credentialForWrite())
    }

    @Test fun aMismatchedOrStrangeReturnIsIgnoredSilentlyAndKeepsWaiting() = runTest {
        val storage = MemorySecrets()
        val a = auth(storage)
        beginAndState(a, storage)
        assertEquals(AimogeReturnResult.Ignored, a.handleReturn(returnUrl("Z".repeat(43))))
        assertEquals(AimogeReturnResult.Ignored, a.handleReturn("https://nijiurachan.net/b/aimg/app-auth?requestId=r1"))
        assertEquals(AimogeReturnResult.Ignored, a.handleReturn("com.valoser.futacha://auth/callback?state=short&code=x"))
        assertTrue(a.hasPersistedPending())
        assertEquals(0, requests.count { it.encodedPath == "/app-credentials" })
    }

    @Test fun anExpiredWaitIsDroppedWithoutAnExchange() = runTest {
        val storage = MemorySecrets()
        val a = auth(storage)
        val state = beginAndState(a, storage)
        now += AIMOGE_PENDING_LIFETIME_MILLIS + 1
        assertEquals(AimogeReturnResult.Failed(AIMOGE_PENDING_EXPIRED_MESSAGE), a.handleReturn(returnUrl(state)))
        assertEquals(0, requests.count { it.encodedPath == "/app-credentials" })
        assertFalse(a.hasPersistedPending())
    }

    @Test fun aRejectedExchangeIsNotResentAndAsksForANewApproval() = runTest {
        for (status in listOf(401, 409, 429, 503)) {
            requests.clear()
            exchangeStatus = status
            val storage = MemorySecrets()
            val a = auth(storage)
            val state = beginAndState(a, storage)
            assertEquals(AimogeReturnResult.Failed(AIMOGE_RETRY_APPROVAL_MESSAGE), a.handleReturn(returnUrl(state)))
            assertEquals(AimogeReturnResult.Ignored, a.handleReturn(returnUrl(state)))
            assertEquals(1, requests.count { it.encodedPath == "/app-credentials" }, "status $status")
            assertFalse(a.hasPersistedPending())
            assertFalse(a.status.value.approved)
        }
    }

    @Test fun aRefusedStartOpensNoBrowserAndLeavesNoWait() = runTest {
        startStatus = 429
        val storage = MemorySecrets()
        val a = auth(storage)
        assertEquals(AimogeBeginResult.Failed(AIMOGE_START_RATE_LIMITED_MESSAGE), a.begin("aimg"))
        assertFalse(a.hasPersistedPending())
        startStatus = 409
        assertEquals(AimogeBeginResult.Failed(AIMOGE_START_REFUSED_MESSAGE), a.begin("aimg"))
        startStatus = 401
        assertEquals(AimogeBeginResult.Failed(AIMOGE_START_REFUSED_MESSAGE), a.begin("aimg"))
        assertFalse(a.hasPersistedPending())
    }

    @Test fun anApprovalPageOutsideNijiurachanIsNotOpened() = runTest {
        assertTrue(isAimogeApprovalPage("https://nijiurachan.net/b/aimg/app-auth?requestId=r1", "aimg"))
        assertFalse(isAimogeApprovalPage("https://evil.example/b/aimg/app-auth", "aimg"))
        assertFalse(isAimogeApprovalPage("http://nijiurachan.net/b/aimg/app-auth", "aimg"))
        // Opened as returned (guide): only https on nijiurachan.net is checked.
        assertTrue(isAimogeApprovalPage("https://nijiurachan.net/app-auth/r1", "aimg"))
        assertFalse(isAimogeApprovalPage("https://user@nijiurachan.net/b/aimg/app-auth", "aimg"))
        assertFalse(isAimogeApprovalPage("https://nijiurachan.net.evil.example/b/aimg/app-auth", "aimg"))
    }

    @Test fun anUnreadableStoreCanBeResetAndApprovedAgain() = runTest {
        var broken = true
        var text: String? = "old"
        val storage = object : AimogeSecretStorage {
            override fun read(): String? = if (broken) throw IllegalStateException("key gone") else text
            override fun write(value: String) { text = value }
            override fun reset() { broken = false; text = null }
        }
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        a.refresh()
        assertTrue(a.status.value.unreadable)
        assertTrue(a.resetUnreadable())
        assertFalse(a.status.value.unreadable)
        assertFalse(a.status.value.approved)
        assertTrue(a.begin("aimg") is AimogeBeginResult.Open)
    }

    @Test fun aStoreThatHasBecomeReadableAgainIsNotWipedByTheReset() = runTest {
        var broken = true
        var resets = 0
        val storage = object : AimogeSecretStorage {
            var text: String? = null
            override fun read(): String? = if (broken) throw IllegalStateException("device locked") else text
            override fun write(value: String) { text = value }
            override fun reset() { resets++; text = null }
        }
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        a.refresh()
        assertTrue(a.status.value.unreadable)
        broken = false // unlocked while the settings page still shows "unreadable"
        assertTrue(a.resetUnreadable())
        assertEquals(0, resets)
        assertFalse(a.status.value.unreadable)
    }

    @Test fun aDeniedOrCancelledReturnIsToldAndDropsTheWait() = runTest {
        for ((error, message) in listOf("access_denied" to AIMOGE_APPROVAL_DENIED_MESSAGE, "cancelled" to AIMOGE_APPROVAL_CANCELLED_MESSAGE)) {
            val storage = MemorySecrets()
            val a = auth(storage)
            val state = beginAndState(a, storage)
            assertEquals(AimogeReturnResult.Ignored, a.handleReturn("$AIMOGE_REDIRECT_URI?error=$error&state=${"Z".repeat(43)}"))
            assertEquals(AimogeReturnResult.Ignored, a.handleReturn("$AIMOGE_REDIRECT_URI?error=$error"))
            assertEquals(AimogeReturnResult.Ignored, a.handleReturn("$AIMOGE_REDIRECT_URI?error=$error&state=bad!state"))
            assertTrue(a.hasPersistedPending())
            assertEquals(AimogeReturnResult.Failed(message), a.handleReturn("$AIMOGE_REDIRECT_URI?error=$error&state=$state"))
            assertFalse(a.hasPersistedPending())
        }
        assertEquals(0, requests.count { it.encodedPath == "/app-credentials" })
    }

    @Test fun aDisabledApprovalIsToldApartAndNotRetried() = runTest {
        startStatus = 503
        errorCode = "APP_AUTH_DISABLED"
        val a = auth(MemorySecrets())
        assertEquals(AimogeBeginResult.Failed(AIMOGE_AUTH_DISABLED_MESSAGE), a.begin("aimg"))
        assertEquals(1, requests.count { it.encodedPath == "/app-authorizations" })
        assertFalse(a.hasPersistedPending())
    }

    @Test fun revokingAlwaysRemovesTheLocalCredential() = runTest {
        for (mode in listOf("ok", "429", "throws")) {
            requests.clear()
            revokeStatus = if (mode == "429") 429 else 204
            revokeThrows = mode == "throws"
            exchangeStatus = 201
            val storage = MemorySecrets()
            val a = auth(storage)
            a.handleReturn(returnUrl(beginAndState(a, storage)))
            val result = a.revoke()
            if (mode == "ok") assertEquals(AimogeRevokeResult.Revoked, result)
            else assertEquals(AimogeRevokeResult.ServerUnconfirmed(AIMOGE_REVOKE_UNCONFIRMED_MESSAGE), result)
            assertNull(a.credentialForWrite())
            assertFalse(a.status.value.approved)
            assertFalse(credentialValue in storage.value.orEmpty())
            val revoke = requests.last { it.encodedPath == "/app-credentials/current" }
            assertEquals(credentialValue, revoke.header("x-aimg-token"))
            assertEquals("aimg", revoke.header("X-Board-Key"))
        }
    }

    @Test fun iosKeepsTheWaitInMemoryOnly() = runTest {
        val storage = MemorySecrets()
        val a = auth(storage, persist = false)
        val state = beginAndState(a, storage)
        assertFalse(a.hasPersistedPending())
        assertTrue(a.hasMemoryPending())
        assertFalse(state in storage.value.orEmpty())
        a.cancelPending()
        assertEquals(AimogeReturnResult.Ignored, a.handleReturn(returnUrl(state)))
    }

    @Test fun theStatusSaysSoonTheDayBefore() = runTest {
        val storage = MemorySecrets()
        val a = auth(storage)
        a.handleReturn(returnUrl(beginAndState(a, storage)))
        val expires = a.status.value.expiresAtMillis!!
        assertFalse(a.status.value.expiresSoon)
        now = expires - AIMOGE_EXPIRES_SOON_MILLIS + 1
        a.refresh()
        assertTrue(a.status.value.expiresSoon)
        now = expires + 1
        a.refresh()
        assertFalse(a.status.value.approved)
        assertNull(a.credentialForWrite())
    }

    // Audit 90: with the clock moved back, a wait or a held draft stayed valid for as long as the clock was moved.
    @Test fun aClockMovedBackDoesNotLengthenTheWaitOrTheHeldDraft() = runTest {
        val storage = MemorySecrets()
        val a = auth(storage)
        val state = beginAndState(a, storage)
        now -= 60 * 60 * 1000L
        assertEquals(AimogeReturnResult.Failed(AIMOGE_PENDING_EXPIRED_MESSAGE), a.handleReturn(returnUrl(state)))
        assertEquals(0, requests.count { it.encodedPath == "/app-credentials" })
        // A clock corrected by a few seconds keeps a fresh wait.
        assertFalse(aimogePendingExpired(createdAtMillis = now + 30_000, nowMillis = now))

        a.holdDraft(AimogeHeldDraft(boardUrl = "https://nijiurachan.net/b/aimg/", threadId = "t1", body = "本文"))
        now -= 2 * AIMOGE_HELD_DRAFT_LIFETIME_MILLIS
        a.discardExpired()
        assertTrue("本文" in storage.value.orEmpty(), "the text is kept and re-stamped")
        now += AIMOGE_HELD_DRAFT_LIFETIME_MILLIS + 1
        a.discardExpired()
        assertFalse("本文" in storage.value.orEmpty())
    }

    @Test fun aHeldDraftComesBackOnceAndIsDroppedAfterADay() = runTest {
        val storage = MemorySecrets()
        val a = auth(storage)
        val draft = AimogeHeldDraft(boardUrl = "https://nijiurachan.net/b/aimg/", threadId = "t1", body = "本文", email = "sage", attachmentPaths = listOf("/tmp/a.png"))
        a.holdDraft(draft)
        assertNull(a.takeHeldDraft("https://nijiurachan.net/b/aimg/", "t2"))
        assertEquals("本文", a.takeHeldDraft("https://nijiurachan.net/b/aimg/", "t1")?.body)
        assertNull(a.takeHeldDraft("https://nijiurachan.net/b/aimg/", "t1"))
        a.holdDraft(draft)
        now += AIMOGE_HELD_DRAFT_LIFETIME_MILLIS + 1
        a.discardExpired()
        assertNull(a.takeHeldDraft("https://nijiurachan.net/b/aimg/", "t1"))
        assertFalse("本文" in storage.value.orEmpty())
    }

    @Test fun aChangedDeleteKeyNeedsTheConsentAgain() = runTest {
        val a = auth()
        a.setDeleteKey("abcdefgh")
        a.setDeleteKeyConsent(true)
        assertTrue(a.status.value.deleteKeyConsented)
        a.setDeleteKey("abcdefgh")
        assertTrue(a.status.value.deleteKeyConsented)
        a.setDeleteKey("12345678")
        assertFalse(a.status.value.deleteKeyConsented)
    }

    @Test fun noSecretReachesAnExceptionMessageOrToString() = runTest {
        revokeThrows = true
        val e = runCatching { AimogeAuthApi(client().http).revoke("aimg", credentialValue) }.exceptionOrNull()
        assertIs<AimogeAuthException>(e)
        assertNull(e.cause)
        val text = e.toString() + e.message
        assertFalse(credentialValue in text)
        assertFalse("nijiurachan" in text)
        exchangeStatus = 409
        val x = runCatching { AimogeAuthApi(client().http).exchange("aimg", "A".repeat(43), "V".repeat(64)) }.exceptionOrNull()!!
        assertFalse("A".repeat(43) in x.toString() + x.message)
        assertFalse("V".repeat(64) in x.toString() + x.message)
        assertFalse(credentialValue in AimogeCredential(credentialValue, "id", 0).toString())
        assertFalse("requestId" in AimogeBeginResult.Open("https://nijiurachan.net/b/aimg/app-auth?requestId=r1").toString())
        assertFalse("A".repeat(43) in parseAimogeAuthReturn(returnUrl("S".repeat(43)))!!.toString())
    }

    @Test fun withoutASecretStoreNothingStarts() = runTest {
        val a = auth(storage = null)
        assertEquals(AimogeBeginResult.Failed(AIMOGE_UNSUPPORTED_MESSAGE), a.begin("aimg"))
        assertEquals(0, requests.size)
        assertFalse(a.status.value.supported)
    }

    @Test fun anUnreadableStoreIsToldApartAndNeverOverwritten() = runTest {
        val storage = FlakySecrets()
        storage.value = """{"deleteKey":"keep-me","deleteKeyConsentAtMillis":1}"""
        storage.readFails = true
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        a.refresh() // the first read runs off the caller's thread; wait for it
        assertTrue(a.status.value.unreadable, "an unreadable store is not 'not approved'")
        assertFalse(a.setDeleteKey("other"), "nothing is written over what could not be read")
        assertIs<AimogeBeginResult.Failed>(a.begin("aimg"))
        assertEquals("""{"deleteKey":"keep-me","deleteKeyConsentAtMillis":1}""", storage.value)
        storage.readFails = false
        a.refresh()
        assertFalse(a.status.value.unreadable)
        assertTrue(a.status.value.hasDeleteKey)
    }

    /** The look for a key fails once, then the store answers again: the person's key and their consent are as they were. */
    @Test fun aKeyThatCouldNotBeReadIsNeverTakenForNoneNorReplaced() = runTest {
        val stored = """{"deleteKey":"keep-me","deleteKeyConsentAtMillis":1}"""
        val storage = FlakySecrets()
        storage.value = stored
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        a.refresh()
        storage.readFails = true
        assertEquals(AimogeStoredDeleteKey.NotRead, a.deleteKey())
        assertFalse(a.ensureDeleteKey(), "whether there is a key cannot be told")
        storage.readFails = false
        assertTrue(a.ensureDeleteKey())
        assertEquals(stored, storage.value, "the key was replaced after one failed read")
        assertEquals("keep-me", assertIs<AimogeStoredDeleteKey.Held>(a.deleteKey()).key)
    }

    @Test fun aFailedSaveIsAFailureNotAThrow() = runTest {
        val storage = FlakySecrets()
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        val open = a.begin("aimg")
        assertIs<AimogeBeginResult.Open>(open)
        val state = Regex("\"state\":\"([^\"]+)\"").find(bodies.last())!!.groupValues[1]
        storage.writeFails = true
        val result = a.handleReturn(returnUrl(state))
        assertEquals(AimogeReturnResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE), result)
        assertTrue(requests.none { it.encodedPath == "/app-credentials" }, "the code is not sent while the waiting state stays")
        assertFalse(a.setDeleteKey("k"))
        assertFalse(a.setDeleteKeyConsent(true))
    }

    // Audit 88: a credential the server refused stayed usable (and "approved") when removing it could not be saved.
    @Test fun aRefusedCredentialIsUnusableEvenWhenItsRemovalFails() = runTest {
        val storage = FlakySecrets()
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        assertIs<AimogeBeginResult.Open>(a.begin("aimg"))
        val state = Regex("\"state\":\"([^\"]+)\"").find(bodies.last())!!.groupValues[1]
        assertEquals(AimogeReturnResult.Approved, a.handleReturn(returnUrl(state)))
        assertEquals(credentialValue, a.credentialForWrite())
        storage.writeFails = true
        assertFalse(a.forgetCredential(credentialValue))
        assertNull(a.credentialForWrite())
        assertEquals(AimogeStored.None, a.writeIdentity())
        assertFalse(a.status.value.approved)
        assertTrue(credentialValue in storage.value.orEmpty(), "the store still holds it")
        // The next use retries the removal.
        storage.writeFails = false
        assertNull(a.credentialForWrite())
        assertFalse(credentialValue in storage.value.orEmpty())
    }

    // Audit 45: a refusal or a cancel whose removal of the wait could not be saved ended as if the wait was gone.
    @Test fun aRefusalOrCancelThatCannotBeSavedKeepsTheWait() = runTest {
        val storage = FlakySecrets()
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        assertIs<AimogeBeginResult.Open>(a.begin("aimg"))
        val state = Regex("\"state\":\"([^\"]+)\"").find(bodies.last())!!.groupValues[1]
        storage.writeFails = true
        assertEquals(
            AimogeReturnResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE),
            a.handleReturn("$AIMOGE_REDIRECT_URI?error=access_denied&state=$state")
        )
        assertTrue(a.hasPersistedPending())
        assertFalse(a.cancelPending())
        assertTrue(a.hasPersistedPending())
        storage.writeFails = false
        assertEquals(
            AimogeReturnResult.Failed(AIMOGE_APPROVAL_DENIED_MESSAGE),
            a.handleReturn("$AIMOGE_REDIRECT_URI?error=access_denied&state=$state")
        )
        assertFalse(a.hasPersistedPending())
        assertTrue(a.cancelPending())
    }

    @Test fun aValueOverTheKeychainReadLimitIsRefused() = runTest {
        val storage = FlakySecrets()
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        assertTrue(a.setDeleteKey("k"))
        assertFalse(a.holdDraft(AimogeHeldDraft(boardUrl = "https://nijiurachan.net/b/ai2/", body = "あ".repeat(30_000))))
        assertTrue(storage.value!!.encodeToByteArray().size <= AIMOGE_SECRETS_MAX_BYTES)
    }

    /** Audit 43: decrypted text that does not parse is unreadable, not empty (a save would overwrite it). */
    @Test fun anUnparsableStoreIsUnreadableAndNeverOverwritten() = runTest {
        val storage = FlakySecrets()
        storage.value = "not json"
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        a.refresh()
        assertTrue(a.status.value.unreadable)
        assertFalse(a.setDeleteKey("x"))
        assertEquals("not json", storage.value)
    }

    /** Audit 44: a revoke whose read failed must not report "revoked" (nothing was removed or sent). */
    @Test fun aRevokeWithAnUnreadableStoreIsNotReportedAsDone() = runTest {
        val storage = FlakySecrets()
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        val open = a.begin("aimg")
        assertIs<AimogeBeginResult.Open>(open)
        val state = Regex("\"state\":\"([^\"]+)\"").find(bodies.last())!!.groupValues[1]
        assertEquals(AimogeReturnResult.Approved, a.handleReturn(returnUrl(state)))
        storage.readFails = true
        val result = a.revoke()
        assertFalse(result == AimogeRevokeResult.Revoked, "$result")
        assertEquals(0, requests.count { it.encodedPath == "/app-credentials/current" })
    }

    /**
     * The server is asked outside the store's lock: while it is slow to answer a start, an exchange or a revoke, the
     * store is used at once (a post asks for its credential). Each request is held in turn.
     */
    @Test fun aSlowServerDoesNotHoldTheStore() = kotlinx.coroutines.runBlocking {
        val storage = MemorySecrets()
        val a = auth(storage)
        suspend fun whileHeld(path: String, step: suspend () -> Unit) {
            heldPath = path
            heldReached = kotlinx.coroutines.CompletableDeferred()
            heldRelease = kotlinx.coroutines.CompletableDeferred()
            val running = launch(kotlinx.coroutines.Dispatchers.Default) { step() }
            kotlinx.coroutines.withTimeout(10_000) { heldReached.await() }
            val used = kotlinx.coroutines.withTimeoutOrNull(2_000) { a.credentialForWrite(); a.refresh(); true }
            heldRelease.complete(Unit)
            running.join()
            heldPath = null
            assertEquals(true, used, "the store was held while $path was out")
        }
        lateinit var state: String
        whileHeld("/app-authorizations") { state = beginAndState(a, storage) }
        whileHeld("/app-credentials") { assertEquals(AimogeReturnResult.Approved, a.handleReturn(returnUrl(state))) }
        assertEquals(credentialValue, a.credentialForWrite())
        whileHeld("/app-credentials/current") { assertEquals(AimogeRevokeResult.Revoked, a.revoke()) }
        assertNull(a.credentialForWrite())
    }

    /** A reset while a start was out leaves no waiting approval of the store that was there. */
    @Test fun aStartOutDuringAResetIsNotKept() = kotlinx.coroutines.runBlocking {
        // A store that cannot be read until it is reset (a key lost while the start was out).
        val storage = object : AimogeSecretStorage {
            @Volatile var broken = false
            @Volatile var value: String? = null
            override fun read(): String? { if (broken) throw IllegalStateException("locked"); return value }
            override fun write(value: String) { this.value = value }
            override fun reset() { broken = false; value = null }
        }
        val a = AimogeAuth(storage, AimogeAuthApi(client().http), persistPending = true, nowMillis = { now })
        heldPath = "/app-authorizations"
        val begun = async(kotlinx.coroutines.Dispatchers.Default) { a.begin("aimg") }
        kotlinx.coroutines.withTimeout(10_000) { heldReached.await() }
        storage.broken = true
        assertTrue(a.resetUnreadable())
        heldRelease.complete(Unit)
        assertIs<AimogeBeginResult.Failed>(begun.await())
        assertFalse(storage.value.orEmpty().contains("pending\":{"), "no waiting approval was written")
    }
}
