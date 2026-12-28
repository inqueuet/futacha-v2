package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.aimoge.AIMOGE_POLL_LINK_PREFIX
import com.valoser.futacha.shared.network.aimoge.AimogeActionOutcome
import com.valoser.futacha.shared.network.aimoge.AimogeAuth
import com.valoser.futacha.shared.network.aimoge.AimogeAuthApi
import com.valoser.futacha.shared.network.aimoge.AimogeAuthRegistry
import com.valoser.futacha.shared.network.aimoge.AimogeNotices
import com.valoser.futacha.shared.network.aimoge.AimogePollLinks
import com.valoser.futacha.shared.network.aimoge.AimogePromptRequest
import com.valoser.futacha.shared.network.aimoge.AimogePrompts
import com.valoser.futacha.shared.network.aimoge.AimogeReplyRequest
import com.valoser.futacha.shared.network.aimoge.AimogeWriteOutcome
import com.valoser.futacha.shared.network.aimoge.AimogeRequestLedger
import com.valoser.futacha.shared.network.aimoge.AimogeSecretStorage
import com.valoser.futacha.shared.network.aimoge.AimogeWriteApi
import com.valoser.futacha.shared.network.aimoge.AimogeWriteRepository
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.encodeUtf8
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val WBOARD = "https://nijiurachan.net/b/ai2/"
private const val WTHREAD = "01a1ab6e-57e8-755b-a01c-66792ff13aef"
private const val OP_UUID = "01a1ab6e-57e8-755a-8c24-61da88f0bd4d"
private const val TOKEN = "tok-secret-1"
private const val KEY = "key-secret-1"

private class Memory(var text: String? = null) : AimogeSecretStorage {
    /** The read (counted from 1) that fails, as with a locked Keystore; 0 = none, -1 = every one. */
    var failsAt = 0
    var reads = 0
    override fun read(): String? { reads++; if (failsAt == -1 || reads == failsAt) throw IllegalStateException("locked"); return text }
    override fun write(value: String) { text = value }
}

/** The repository's writes with a fake server only (FakeHttp over OkHttp): nothing is ever sent to the real site. */
class AimogeWriteFlowTest {
    private fun pic(bytes: ByteArray, name: String) =
        com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(bytes, name))
    private val requests = mutableListOf<FakeRequest>()
    private val bodies = mutableListOf<String>()
    private var beforePost: suspend () -> Unit = {}
    private var postStatus = 201
    private var postBody = """{"threadId":"$WTHREAD","postId":"$OP_UUID","seq":0,"status":"public"}"""
    private var threadJson = AimogeFixtures.THREAD
    private var stateJson = """{"newPosts":[],"postStates":[]}"""
    private var voteStatus = 200
    private var policyJson: String? = null
    private var limitsJson: String? = null
    private var presigns = 0
    private var interestStatus = 204
    private var interestJson = "{}"

    private val altcha = run {
        val hex = ("salt7".encodeUtf8().sha256().hex())
        """{"algorithm":"SHA-256","challenge":"$hex","maxnumber":50,"salt":"salt","signature":"sig"}"""
    }

    private fun client() = FakeHttp(HttpStack.OkHttp) { request ->
        requests += request
        bodies += request.bodyText
        val path = request.encodedPath
        val json = mapOf("Content-Type" to "application/json")
        when {
            path == "/client-policy" -> policyJson?.let { respond(it, 200, json) } ?: respond("{}", 404, json)
            path.startsWith("/thread-limits/") -> limitsJson?.let { respond(it, 200, json) } ?: respond("{}", 404, json)
            path == "/attachments/presign" -> respond("""{"attachmentId":"11111111-1111-4111-8111-11111111111${presigns++}","uploadUrl":null}""", 200, json)
            path.endsWith("/close") -> respond("{}", 200, json)
            path.endsWith("/relay/stop") -> respond("{}", 200, json)
            path.endsWith("/interest") -> if (request.method == "GET") respond(interestJson, 200, json) else respond("", interestStatus, json)
            path == "/threads/ai2" && request.method == "POST" -> respond(postBody, postStatus, json)
            path == "/altcha" -> respond(altcha, 200, json)
            path.startsWith("/threads/") && path.endsWith("/state") -> respond(stateJson, 200, json)
            path.startsWith("/thread/") -> respond(threadJson, 200, json)
            path.endsWith("/posts") && request.method == "POST" -> {
                beforePost()
                respond(postBody, postStatus, json)
            }
            path.endsWith("/poll/vote") -> respond(
                """{"isClosed":false,"selectedOptionId":"o1","results":{"totalVotes":1,"options":[{"optionId":"o1","voteCount":1}]}}""",
                voteStatus, json
            )
            path.contains("/reactions/") -> respond("{}", 200, json)
            path.endsWith("/report") -> respond("{}", 201, json)
            else -> respond("{}", 404, json)
        }
    }

    private fun secrets(consented: Boolean, key: String? = KEY) = buildString {
        append("""{"credential":{"credential":"$TOKEN","credentialId":"c1","expiresAtMillis":${Long.MAX_VALUE},"boardSlug":"ai2"}""")
        if (key != null) append(""","deleteKey":"$key"""")
        if (consented) append(""","deleteKeyConsentAtMillis":1""")
        append("}")
    }

    private var ids = 0
    /** How far the repository's clock runs ahead: past the gap between automatic reads. */
    private var lateBy = 0L
    private fun repo(storage: Memory, ledgerStorage: AimogeSecretStorage = Memory()): AimogeBoardRepository {
        val http = client().http
        AimogeAuthRegistry.auth = AimogeAuth(storage, AimogeAuthApi(http), persistPending = true)
        val r = AimogeBoardRepository(http, nowMillis = { System.currentTimeMillis() + lateBy })
        r.writerOverride = AimogeWriteRepository(
            AimogeWriteApi(http), { AimogeAuthRegistry.auth }, AimogeRequestLedger(ledgerStorage),
            appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            newRequestId = { "00000000-0000-4000-8000-00000000000${ids++}" }
        )
        return r
    }

    @BeforeTest fun on() {
        AimogeAvailability.sitesEnabled = true; AimogeAvailability.unverifiedPostingEnabled = true; AimogeAvailability.unverifiedDelEnabled = true
        // A repository another test class left open keeps its poll link (process-wide): the link tests start from none.
        AimogePollLinks.handler = null
    }
    @AfterTest fun off() {
        AimogeAvailability.sitesEnabled = false; AimogeAvailability.unverifiedPostingEnabled = false; AimogeAvailability.unverifiedDelEnabled = false
        AimogeAuthRegistry.auth = null; AimogeNotices.closeAll(); AimogePollLinks.handler = null
    }

    private fun sent(path: String) = requests.indices.filter { requests[it].encodedPath.endsWith(path) }

    @Test
    fun aSuccessfulPostStaysSuccessfulWhenTheDeviceLocksBeforeLedgerCleanup() = runTest {
        var durable: String? = null
        val ledgerStore = object : AimogeSecretStorage {
            override fun read(): String? = durable
            override fun write(value: String) {
                check(sent("/posts").isEmpty()) { "Keychain locked after POST" }
                durable = value
            }
        }
        val r = repo(Memory(secrets(consented = true)), ledgerStore)
        val number = r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", null, true)
        assertEquals("100493594", number)
        assertEquals(1, sent("/posts").size)
        assertTrue(durable!!.contains("requestId"), "the original durable id stays available for idempotent recovery")
    }

    /**
     * Audit 87: an IDEMPOTENCY_CONFLICT used to drop the record and set "confirm first" in two saves. When the second
     * save was lost, the next send got a fresh requestId with no confirmation (a possible duplicate post).
     */
    @Test
    fun aConflictNeverLosesBothTheRecordAndTheConfirmation() = runTest {
        var durable: String? = null
        var writesAfterPost = 0
        val ledgerStore = object : AimogeSecretStorage {
            override fun read(): String? = durable
            override fun write(value: String) {
                if (sent("/posts").isNotEmpty() && ++writesAfterPost >= 2) error("process died")
                durable = value
            }
        }
        val writer = repo(Memory(secrets(consented = true)), ledgerStore).writerOverride!!
        postStatus = 409
        postBody = """{"error":{"code":"IDEMPOTENCY_CONFLICT","message":"x"}}"""
        runCatching { writer.reply(AimogeReplyRequest("ai2", WTHREAD, "本文")) }
        writesAfterPost = -100
        postStatus = 201
        postBody = """{"threadId":"$WTHREAD","postId":"$OP_UUID","seq":0}"""
        val again = writer.reply(AimogeReplyRequest("ai2", WTHREAD, "本文"))
        val ids = sent("/posts").map { Json.parseToJsonElement(bodies[it]).jsonObject["requestId"] }
        assertTrue(again is AimogeWriteOutcome.ConfirmFirst || ids.distinct().size == 1, "$again $ids")
    }

    @Test
    fun cancellingTheScreenDoesNotReleaseTheSendLock() = runTest {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        beforePost = { entered.complete(Unit); finish.await() }
        val writer = repo(Memory(secrets(consented = true))).writerOverride!!
        val request = AimogeReplyRequest("ai2", WTHREAD, "本文")
        val waitingScreen = async { writer.reply(request) }
        try {
            entered.await()
            waitingScreen.cancelAndJoin()
            assertEquals(1, writer.heldKeyLockCount())
            assertTrue(writer.reply(request) is AimogeWriteOutcome.Refused)
            assertEquals(1, sent("/posts").size)
        } finally {
            finish.complete(Unit)
            withContext(Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(5_000) {
                    while (writer.heldKeyLockCount() != 0) kotlinx.coroutines.delay(10)
                }
            }
        }
    }

    /** Every answer that is no yes: a definite refusal leaves the record as it was before the send, any other says unknown. */
    @Test
    fun aRefusedReplyLeavesNoRecordOfAResultNotKnown() = runTest {
        for (earlierUnknown in listOf(false, true)) {
            for ((status, code) in listOf(401 to "TOKEN_EXPIRED", 422 to "TOKEN_INVALID", 400 to "SOMETHING_NEW", 403 to "SOMETHING_NEW",
                413 to "SOMETHING_NEW", 429 to "SOMETHING_NEW", 302 to "SOMETHING_NEW", 409 to "SOMETHING_NEW", 500 to "SOMETHING_NEW", 503 to "SOMETHING_NEW")) {
                val storage = Memory(secrets(consented = true))
                val writer = repo(storage).writerOverride!!
                if (earlierUnknown) {
                    postStatus = 503
                    postBody = "{}"
                    assertTrue(writer.reply(AimogeReplyRequest("ai2", WTHREAD, "本文")) is AimogeWriteOutcome.Unconfirmed)
                }
                postStatus = status
                postBody = """{"error":{"code":"$code","message":"x"}}"""
                val outcome = writer.reply(AimogeReplyRequest("ai2", WTHREAD, "本文"))
                val where = "$status $code, an earlier send not known: $earlierUnknown: $outcome"
                val refused = status in 400..499 && status != 409
                assertEquals(refused, outcome is AimogeWriteOutcome.Failed, where)
                assertEquals(!refused || earlierUnknown, writer.hasUnconfirmed("ai2", WTHREAD), where)
            }
        }
    }

    @Test
    fun aRejectedTokenDropsTheStoredApproval() = runTest {
        for ((status, code) in listOf(401 to "TOKEN_EXPIRED", 422 to "TOKEN_INVALID")) {
            val storage = Memory(secrets(consented = true))
            val writer = repo(storage).writerOverride!!
            postStatus = status
            postBody = """{"error":{"code":"$code","message":"x"}}"""
            val outcome = writer.reply(AimogeReplyRequest("ai2", WTHREAD, "本文"))
            assertTrue(outcome is AimogeWriteOutcome.Failed && outcome.needsApproval, "$outcome")
            assertFalse(storage.text!!.contains(TOKEN))
            AimogeAuthRegistry.auth!!.refresh()
            assertFalse(AimogeAuthRegistry.auth!!.status.value.approved)
        }
    }

    /**
     * A reply refused before it left the phone is a failure, not 「結果を確認できませんでした」: nothing reached あいもげ.
     * One that may have reached it stays unconfirmed.
     */
    @Test
    fun aReplyRefusedBeforeItIsSentIsAFailureAndOneLostOnTheWayIsUnconfirmed() = runTest {
        val writer = repo(Memory(secrets(consented = true))).writerOverride!!
        beforePost = { throw com.valoser.futacha.shared.network.RequestNotSentException("refused") }
        val refused = writer.reply(AimogeReplyRequest("ai2", WTHREAD, "本文"))
        assertTrue(refused is AimogeWriteOutcome.Failed && "届いていません" in refused.message && refused.kept, "$refused")
        // As any failure before the post leaves it: tried again, it is sent.
        beforePost = {}
        assertTrue(writer.reply(AimogeReplyRequest("ai2", WTHREAD, "本文")) is AimogeWriteOutcome.Posted)
        val other = repo(Memory(secrets(consented = true))).writerOverride!!
        beforePost = { throw java.io.IOException("reset") }
        assertTrue(other.reply(AimogeReplyRequest("ai2", WTHREAD, "本文")) is AimogeWriteOutcome.Unconfirmed)
    }

    @Test
    fun aRecordedReplyCanBeResentWithTheSameId() = runTest {
        val writer = repo(Memory(secrets(consented = true))).writerOverride!!
        postBody = "{}"
        assertTrue(writer.reply(AimogeReplyRequest("ai2", WTHREAD, "本文")) is AimogeWriteOutcome.Unconfirmed)
        postBody = """{"threadId":"$WTHREAD","postId":"$OP_UUID","seq":0}"""
        assertTrue(writer.resendRecorded("ai2", WTHREAD) is AimogeWriteOutcome.Posted)
        val ids = sent("/posts").map { Json.parseToJsonElement(bodies[it]).jsonObject["requestId"] }
        assertEquals(2, ids.size)
        assertEquals(ids.first(), ids.last())
    }

    @Test
    fun anUnreadableLedgerPreventsAllWritesToTheServer() = runTest {
        val r = repo(Memory(secrets(consented = true)), object : AimogeSecretStorage {
            override fun read(): String? = error("Keychain locked")
            override fun write(value: String) = error("must not overwrite")
        })
        assertFailsWith<NetworkException> { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", null, true) }
        assertTrue(sent("/posts").isEmpty())
        assertTrue(sent("/altcha").isEmpty())
    }

    @Test
    fun aReplyCarriesTheTokenTheBoardKeyAndNoNameOrScreenKey() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        val number = withContext(Dispatchers.Default) {
            r.replyToThread(WBOARD, WTHREAD, "名無し", "SAGE　someone@example.invalid score", "題", "  本文  ", "futaba-key", null, textOnly = true)
        }
        assertEquals("100493594", number, "the new post's number is read back")
        val i = sent("/posts").single()
        val req = requests[i]
        assertEquals(TOKEN, req.header("x-aimg-token"))
        assertEquals("ai2", req.header("X-Board-Key"))
        assertNull(req.header("x-aimg-delete-key"), "a post sends the key in the body only")
        val body = Json.parseToJsonElement(bodies[i]).jsonObject
        assertEquals("本文", (body["body"] as JsonPrimitive).content)
        assertEquals(KEY, (body["deleteKey"] as JsonPrimitive).content, "the あいもげ key, not the screen's")
        assertEquals("sage score", (body["act"] as JsonPrimitive).content, "the site's own words, and nothing else of the field")
        assertFalse("sage" in body, "the site ignores it since 2026-12-15")
        assertFalse("name" in body || "subject" in body || "email" in body)
        assertTrue(sent("/altcha").single() < i, "a fresh Altcha right before the post")
        assertEquals(0, r.writerOverride!!.heldKeyLockCount(), "a finished write leaves no lock in the table (audit L2)")
    }

    /**
     * The site ignores a field it has dropped, without an error: a reply asked to be a sage rose its thread for twelve days.
     * So every field a post is sent with is one of the site's own list (its 2026-12-18 description, read 2026-12-27).
     */
    @Test
    fun aPostIsSentOnlyWithFieldsTheSiteStillReads() {
        val read = setOf("act", "requestId", "body", "altcha", "deleteKey", "attachmentId", "allowImageReplies", "enableThreadRelay",
            "threadNgWords", "duration", "moderation", "attachmentIds", "attachmentSources", "poll", "showThreadOwner")
        val source = java.io.File("src/main/kotlin/network/aimoge/AimogeWrite.kt").readText()
        val writer = source.substring(source.indexOf("suspend fun reply(request: AimogeReplyRequest"))
        val fields = Regex("""\bput\("(\w+)"""").findAll(writer.substringBefore("sha256")).map { it.groupValues[1] }.toSet()
        val otherRequests = setOf("fromSeq", "toSeq", "reason", "detail", "optionId", "kind", "occurrenceAt", "enabled")
        assertTrue(fields.containsAll(setOf("act", "body", "deleteKey", "altcha", "requestId", "attachmentIds")), "the fields were found: $fields")
        assertEquals(emptySet(), fields - read - otherRequests)
    }

    @Test
    fun withoutConsentAndNoHostNothingIsSent() = runTest {
        val r = repo(Memory(secrets(consented = false)))
        val e = assertFailsWith<NetworkException> {
            withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", null, true) }
        }
        assertEquals(AIMOGE_CONSENT_DECLINED_MESSAGE, e.message)
        assertTrue(sent("/posts").isEmpty() && sent("/altcha").isEmpty())
    }

    @Test
    fun consentIsAskedAtTheTapAndAKeyIsMadeWhenNoneIsStored() = runTest {
        val storage = Memory(secrets(consented = false, key = null))
        val r = repo(storage)
        AimogePrompts.attachHost()
        try {
            val answerer = CoroutineScope(Dispatchers.Default).async {
                val (request, answer) = AimogePrompts.current.filterNotNull().first()
                assertEquals(AimogePromptRequest.DeleteKeyConsent, request)
                answer.complete(true)
            }
            withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", null, true) }
            answerer.await()
        } finally {
            AimogePrompts.detachHost()
        }
        val body = Json.parseToJsonElement(bodies[sent("/posts").single()]).jsonObject
        val key = (body["deleteKey"] as JsonPrimitive).content
        assertTrue(key.length in 8..64)
        assertTrue(storage.text!!.contains("deleteKeyConsentAtMillis"))
    }

    @Test
    fun anUnknownResultIsNeverResentAndTheRetrySendsTheSameRequestId() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        postStatus = 500
        postBody = """{"message":"oops"}"""
        assertFailsWith<AimogeUnconfirmedWriteException> {
            withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", null, true) }
        }
        assertEquals(1, sent("/posts").size, "sent once, never again by itself")
        postStatus = 201
        postBody = """{"threadId":"$WTHREAD","postId":"$OP_UUID","seq":0,"status":"shadowed"}"""
        withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", null, true) }
        val (a, b) = sent("/posts").map { Json.parseToJsonElement(bodies[it]).jsonObject["requestId"].toString() }
        assertEquals(a, b, "the person's retry sends the same requestId")
        assertTrue(AimogeNotices.queue.value.single().text.isNotBlank(), "a held (shadowed) post is told")
    }

    /**
     * Phase 14 7-6 (12-C2): a post with three pictures whose result is unknown keeps the form's pictures; the person's
     * resend fixes them again and sends the same three under the same requestId, without uploading them again.
     */
    @Test
    fun theResendAfterAFailedPostSendsTheSameThreePictures() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        val form = Any()
        val first = com.valoser.futacha.shared.util.ImageData(png, "a.png")
        val extras = listOf(pic(png.copyOf() + 1, "b.png"), pic(png.copyOf() + 2, "c.png"))
        AimogePendingExtras.set(WBOARD, extras, owner = form, first = first)
        AimogePendingExtras.follow(form, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(first))
        val call: suspend () -> String? = {
            val capture = AimogePendingExtras.captureForPost(WBOARD, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(first))
            withContext(Dispatchers.Default) {
                withAimogeExtras(capture) {
                    r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(first), false)
                }
            }
        }
        try {
            postStatus = 500
            postBody = """{"message":"oops"}"""
            assertFailsWith<AimogeUnconfirmedWriteException> { call() }
            assertEquals(extras, AimogePendingExtras.of(WBOARD, form), "the form keeps its pictures after the failure")
            postStatus = 201
            postBody = """{"threadId":"$WTHREAD","postId":"$OP_UUID","seq":0,"status":"public"}"""
            call()
            val posts = sent("/posts").map { Json.parseToJsonElement(bodies[it]).jsonObject }
            assertEquals(2, posts.size)
            assertEquals(posts[0]["requestId"], posts[1]["requestId"], "the same request")
            assertEquals(posts[0]["attachmentIds"], posts[1]["attachmentIds"], "the same pictures")
            assertEquals(3, (posts[1]["attachmentIds"] as JsonArray).size)
            assertEquals(3, sent("/attachments/presign").size, "each picture uploaded once")
            assertTrue(AimogePendingExtras.of(WBOARD).isEmpty(), "forgotten once posted")
        } finally {
            AimogePendingExtras.clearAll()
        }
    }

    @Test
    fun soudaneAndDelSendTheKeyInItsHeaderOnTheRightPost() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        withContext(Dispatchers.Default) { r.voteSaidane(WBOARD, WTHREAD, "100493594") }
        // The del is chosen by the person on screen (with no screen, nothing is sent: the next test).
        AimogePrompts.attachHost()
        try {
            val answerer = CoroutineScope(Dispatchers.Default).async {
                AimogePrompts.delChoice.filterNotNull().first().complete(com.valoser.futacha.shared.network.aimoge.AimogeDelChoice.Del)
            }
            withContext(Dispatchers.Default) { r.requestDeletion(WBOARD, WTHREAD, "100493594", "110") }
            answerer.await()
        } finally {
            AimogePrompts.detachHost()
        }
        val reactions = requests.filter { it.encodedPath.contains("/reactions/") }
        assertEquals(listOf("/posts/$OP_UUID/reactions/up", "/posts/$OP_UUID/reactions/del"), reactions.map { it.encodedPath })
        assertTrue(reactions.all { it.header("x-aimg-delete-key") == KEY && it.header("x-aimg-token") == TOKEN })
    }

    /** With no screen to ask, del-or-report and the first post's close-or-delete send nothing (they chose del and delete). */
    @Test
    fun withNoScreenToAskNoDelOrDeleteIsSent() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        withContext(Dispatchers.Default) { r.getThread(WBOARD, WTHREAD) }
        val before = requests.size
        assertFailsWith<NetworkException> { withContext(Dispatchers.Default) { r.requestDeletion(WBOARD, WTHREAD, "100493594", "110") } }
        assertFailsWith<NetworkException> {
            withContext(Dispatchers.Default) { r.deleteByUser(WBOARD, WTHREAD, "100493594", password = "", imageOnly = false) }
        }
        assertEquals(emptyList(), requests.drop(before).filter { it.method != "GET" }.map { "${it.method} ${it.encodedPath}" })
    }

    @Test
    fun withTheSiteOffEveryWriteIsRefusedWithoutARequest() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        AimogeAvailability.sitesEnabled = false
        assertFailsWith<NetworkException> { withContext(Dispatchers.Default) { r.voteSaidane(WBOARD, WTHREAD, "100493594") } }
        assertTrue(requests.none { it.method != "GET" })
    }

    @Test
    fun aPollShowsItsVotesAndAnOptionTapAnswersIt() = runTest {
        val root = Json.parseToJsonElement(AimogeFixtures.THREAD).jsonObject
        val posts = (root["posts"] as JsonArray).toMutableList()
        val op = posts[0].jsonObject
        posts[0] = JsonObject(op + ("poll" to Json.parseToJsonElement("""{"options":[{"id":"o1","label":"はい"},{"id":"o2","label":"いいえ"}]}""")))
        threadJson = JsonObject(root + ("posts" to JsonArray(posts))).toString()
        val seq = (op["seq"] as JsonPrimitive).content
        stateJson = """{"newPosts":[],"postStates":[{"seq":$seq,"poll":{"isClosed":false,"selectedOptionId":null,"results":null}}]}"""
        val r = repo(Memory(secrets(consented = true)))
        val page = withContext(Dispatchers.Default) { r.getThread(WBOARD, WTHREAD) }
        val html = page.posts.first().messageHtml
        // Like the Web version: an open poll not answered yet shows no results, only the options to press.
        assertTrue("件 /" !in html && "（選択肢を押すと回答できます）" in html, html)
        val link = "$AIMOGE_POLL_LINK_PREFIX$OP_UUID/o1"
        assertTrue(link in html)
        assertEquals(OP_UUID to "o1", AimogePollLinks.parse(link))
        AimogePrompts.attachHost()
        try {
            for (confirm in listOf(false, true)) {
                val vote = CoroutineScope(Dispatchers.Default).async { AimogePollLinks.handler!!(OP_UUID, "o1") }
                val (prompt, answer) = AimogePrompts.current.filterNotNull().first()
                assertEquals(AimogePromptRequest.Confirm("「はい」に投票しますか？"), prompt)
                assertTrue(requests.none { it.encodedPath.endsWith("/poll/vote") })
                answer.complete(confirm)
                val result = vote.await()
                if (confirm) assertEquals(AIMOGE_POLL_VOTED_MESSAGE, result)
            }
        } finally {
            AimogePrompts.detachHost()
        }
        val vote = requests.single { it.encodedPath.endsWith("/poll/vote") }
        assertEquals(KEY, vote.header("x-aimg-delete-key"))
        assertNull(AimogePollLinks.parse("https://nijiurachan.net/b/ai2/"))
        // The public /state still has no answer; the vote's own answer shows the results (thread 01a1cd5d #72).
        val after = withContext(Dispatchers.Default) { r.getThread(WBOARD, WTHREAD) }.posts.first().messageHtml
        assertTrue("現在の結果" in after && "はい（あなたの回答）　1件 / 100%" in after && "合計 1件" in after, after)
        assertTrue("futacha-poll" !in after, after)
        // An automatic read brings the same public state: the answer given here stays, and no option is offered again.
        val refreshed = withContext(Dispatchers.Default) {
            lateBy = 20_000
            withAimogeAutomaticFetch { r.getThread(WBOARD, WTHREAD) }
        }.posts.first().messageHtml
        assertTrue(requests.last().encodedPath.endsWith("/state"), "the automatic read asks /state")
        assertEquals(after, refreshed)
    }

    @Test
    fun closingAShortLivedRepositoryKeepsTheAppsPollLink() = runTest {
        val app = repo(Memory(secrets(consented = true)))
        val picker = repo(Memory(secrets(consented = true)))
        picker.close()
        assertTrue(AimogePollLinks.handler != null, "the board picker closing must not take the link from the app")
        app.close()
        assertNull(AimogePollLinks.handler)
    }

    @Test
    fun theDelButtonCanReportThePostWithAReason() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        withContext(Dispatchers.Default) { r.getThread(WBOARD, WTHREAD) }
        AimogePrompts.attachHost()
        try {
            val answerer = CoroutineScope(Dispatchers.Default).async {
                AimogePrompts.delChoice.filterNotNull().first().complete(
                    com.valoser.futacha.shared.network.aimoge.AimogeDelChoice.Report(com.valoser.futacha.shared.network.aimoge.AimogeReportReason.ILLEGAL, " 詳細 ")
                )
            }
            withContext(Dispatchers.Default) { r.requestDeletion(WBOARD, WTHREAD, "100493594", "110") }
            answerer.await()
        } finally {
            AimogePrompts.detachHost()
        }
        assertTrue(requests.none { it.encodedPath.contains("/reactions/") }, "a report sends no del")
        val i = sent("/report").single()
        assertEquals("/threads/$WTHREAD/report", requests[i].encodedPath)
        assertEquals(KEY, requests[i].header("x-aimg-delete-key"))
        val body = Json.parseToJsonElement(bodies[i]).jsonObject
        assertEquals("illegal", (body["reason"] as JsonPrimitive).content)
        assertEquals("詳細", (body["detail"] as JsonPrimitive).content)
        assertEquals(body["fromSeq"], body["toSeq"])
    }

    private val policy = """{"boardKey":"ai2","allowedMimeTypes":["image/png","image/jpeg"],"maxFileSizeBytes":100,"maxBodyLength":10,"maxDeleteKeyLength":64,"threadsPerHour":3,"threadCreationCooldownSeconds":60,"replyCreationCooldownSeconds":30,"threadReplyCreationCooldownSeconds":0}"""
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(8)

    @Test
    fun thePolicyRefusesBeforeSendingAndTellsTheLimits() = runTest {
        policyJson = policy
        val r = repo(Memory(secrets(consented = true)))
        suspend fun refused(body: String, file: ByteArray?) = assertFailsWith<NetworkException> {
            withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", body, "", file?.let { com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(it, "a")) }, file == null) }
        }.message!!
        assertTrue("10字まで" in refused("12345678901", null))
        val gif = "GIF89a".encodeToByteArray() + ByteArray(8)
        val type = refused("本文", gif)
        assertTrue("JPG・PNG" in type, type)
        assertTrue("100B" in refused("本文", png + ByteArray(200)))
        assertTrue(sent("/posts").isEmpty() && sent("/altcha").isEmpty(), "nothing is sent")
        withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", null, true) }
        assertTrue("秒待って" in refused("本文2", null), "the reply cooldown is kept")
        assertEquals(1, sent("/posts").size)
    }

    @Test
    fun twoMorePicturesGoUpInOrderAndThePostNamesAllThree() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(8)
        withContext(Dispatchers.Default + AimogeExtraPictures(listOf(pic(jpg, "b.jpg"), pic(png, "c.png")))) {
            r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false)
        }
        assertEquals(3, sent("/attachments/presign").size, "each picture is uploaded once")
        val names = sent("/attachments/presign").map { (Json.parseToJsonElement(bodies[it]).jsonObject["fileName"] as JsonPrimitive).content }
        assertEquals(listOf("a.png", "b.jpg", "c.png"), names, "in the order picked")
        val body = Json.parseToJsonElement(bodies[sent("/posts").single()]).jsonObject
        assertFalse("attachmentId" in body)
        assertEquals((0..2).map { "11111111-1111-4111-8111-11111111111$it" }, (body["attachmentIds"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(3, (body["attachmentSources"] as JsonArray).size)
    }

    @Test
    fun picturesHeldByAPostScreenGoWithTheirFirstAndAreForgottenAfterThePost() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        AimogePendingExtras.set(WBOARD, listOf(pic(png.copyOf() + 1, "b.png")))
        try {
            val capture = AimogePendingExtras.captureForPost(WBOARD, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")))
            withContext(Dispatchers.Default) { withAimogeExtras(capture) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) } }
            val body = Json.parseToJsonElement(bodies[sent("/posts").single()]).jsonObject
            assertEquals(2, (body["attachmentIds"] as JsonArray).size)
            assertTrue(AimogePendingExtras.of(WBOARD).isEmpty(), "forgotten once posted")
        } finally {
            AimogePendingExtras.clearAll()
        }
    }

    /** C-4: a second form picked while the first form's post was on its way: the post forgets only its own pictures. */
    @Test
    fun aPickMadeWhileAPostIsOnItsWayIsNotForgottenByThatPost() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        AimogePendingExtras.set(WBOARD, listOf(pic(png.copyOf() + 1, "b.png")))
        val other = Any()
        val picked = listOf(pic(png.copyOf() + 3, "d.png"), pic(png.copyOf() + 4, "e.png"))
        beforePost = { AimogePendingExtras.set(WBOARD, picked, owner = other, first = com.valoser.futacha.shared.util.ImageData(png, "c.png")) }
        try {
            val capture = AimogePendingExtras.captureForPost(WBOARD, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")))
            withContext(Dispatchers.Default) { withAimogeExtras(capture) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) } }
            val body = Json.parseToJsonElement(bodies[sent("/posts").single()]).jsonObject
            assertEquals(2, (body["attachmentIds"] as JsonArray).size, "the post took its own pictures")
            assertEquals(picked, AimogePendingExtras.of(WBOARD, other), "the newer pick stays for its form")
        } finally {
            beforePost = {}
            AimogePendingExtras.clearAll()
        }
    }

    /**
     * Phase 14 7-6 (12-C2): the post sends only what its form fixed when it was sent. A send that took nothing (no
     * capture) sends one picture even though the shared slot holds another form's pictures for the board by then.
     */
    @Test
    fun aSendWithoutItsFormsCaptureDoesNotTakeAnotherFormsPictures() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        val other = Any()
        val first = com.valoser.futacha.shared.util.ImageData(png, "c.png")
        val picked = listOf(pic(png.copyOf() + 3, "d.png"), pic(png.copyOf() + 4, "e.png"))
        AimogePendingExtras.set(WBOARD, picked, owner = other, first = first)
        AimogePendingExtras.follow(other, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(first))
        try {
            assertEquals(picked, AimogePendingExtras.forPost(WBOARD), "the other form's pictures could go with a post")
            withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) }
            val body = Json.parseToJsonElement(bodies[sent("/posts").single()]).jsonObject
            assertFalse("attachmentIds" in body, "one picture only")
            assertTrue("attachmentId" in body)
            assertEquals(picked, AimogePendingExtras.of(WBOARD, other), "the other form keeps its pictures")
        } finally {
            AimogePendingExtras.clearAll()
        }
    }

    /**
     * Final audit F-1: futacha closes its form as the post is sent; the form's end forgot its pictures before the
     * repository (after ensureWritable) read them, and the post went out with one picture. The post takes them when it
     * is sent and hands them over with the request; they are forgotten once it went out.
     */
    @Test
    fun picturesTakenWhenThePostIsSentGoAfterTheFormClosed() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        val form = Any()
        val first = com.valoser.futacha.shared.util.ImageData(png, "a.png")
        AimogePendingExtras.set(WBOARD, listOf(pic(png.copyOf() + 1, "b.png"), pic(png.copyOf() + 2, "c.png")), owner = form, first = first)
        AimogePendingExtras.follow(form, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(first))
        try {
            val capture = AimogePendingExtras.captureForPost(WBOARD, com.valoser.futacha.shared.util.SanitizedAttachment.forTest(first))
            AimogePendingExtras.park(form, listOf("thread")) // the dialog closed on the next frame
            withContext(Dispatchers.Default) {
                withAimogeExtras(capture) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) }
            }
            val body = Json.parseToJsonElement(bodies[sent("/posts").single()]).jsonObject
            assertEquals(3, (body["attachmentIds"] as JsonArray).size, "the three pictures went")
            AimogePendingExtras.follow(Any(), com.valoser.futacha.shared.util.SanitizedAttachment.forTest(first), listOf("thread"))
            assertTrue(AimogePendingExtras.forPost(WBOARD).isEmpty(), "forgotten once posted")
        } finally {
            AimogePendingExtras.clearAll()
        }
    }

    /** Audit PST-01: a form's pictures go only while the form shows their first; a single picture posts alone. */
    @Test
    fun picturesOfAFormThatNoLongerShowsTheirFirstAreNotSent() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        val form = Any()
        val first = com.valoser.futacha.shared.util.ImageData(png, "a.png")
        AimogePendingExtras.set(WBOARD, listOf(pic(png.copyOf() + 1, "b.png"), pic(png.copyOf() + 2, "c.png")), owner = form, first = first)
        try {
            withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "single.png")), false) }
            val body = Json.parseToJsonElement(bodies[sent("/posts").single()]).jsonObject
            assertFalse("attachmentIds" in body, "only the picture on show goes")
            assertEquals(1, sent("/attachments/presign").size)
        } finally {
            AimogePendingExtras.clearAll()
        }
    }

    @Test
    fun onePictureStillSendsTheSingleIdAndAFourthIsRefusedBeforeSending() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        withContext(Dispatchers.Default) { r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) }
        val body = Json.parseToJsonElement(bodies[sent("/posts").single()]).jsonObject
        assertTrue("attachmentId" in body && "attachmentIds" !in body)
        val before = requests.size
        val e = assertFailsWith<NetworkException> {
            withContext(Dispatchers.Default + AimogeExtraPictures(List(3) { pic(png, "x.png") })) {
                r.replyToThread(WBOARD, WTHREAD, "", "", "", "本文2", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false)
            }
        }
        assertTrue("3個まで" in e.message.orEmpty(), e.message)
        assertTrue(requests.drop(before).none { it.encodedPath == "/attachments/presign" || it.encodedPath.endsWith("/posts") })
    }

    @Test
    fun aNewThreadAsksItsLifetimeFromTheThreadLimits() = runTest {
        policyJson = policy
        limitsJson = """{"activeThreads":3,"inputMode":"hours_minutes","durationHours":6,"minimumMinutes":30,"timeZone":"Asia/Tokyo","nextBoundaryAt":null,"allowR18ThreadCreation":false}"""
        postBody = """{"threadId":"$WTHREAD","postId":"$OP_UUID","seq":0,"status":"public"}"""
        val r = repo(Memory(secrets(consented = true)))
        AimogePrompts.attachHost()
        try {
            val answerer = CoroutineScope(Dispatchers.Default).async {
                val (request, answer) = AimogePrompts.choice.filterNotNull().first()
                assertEquals(listOf("いちばん長く（6時間）", "3時間", "1時間", "30分"), request.options)
                assertTrue("PNG" in request.text, "the board's file rules are shown")
                answer.complete(2)
            }
            val id = withContext(Dispatchers.Default) { r.createThread(WBOARD, "", "", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) }
            answerer.await()
            assertEquals(WTHREAD, id)
        } finally {
            AimogePrompts.detachHost()
        }
        val body = Json.parseToJsonElement(bodies[requests.indexOfLast { it.encodedPath == "/threads/ai2" }]).jsonObject
        assertEquals("1:0", (body["duration"] as JsonPrimitive).content)
        assertEquals("1日2時間", com.valoser.futacha.shared.network.aimoge.aimogeDurationLabel(26 * 60))
        assertEquals("1:2:0", com.valoser.futacha.shared.network.aimoge.aimogeDurationWire(26 * 60, true))
    }

    @Test
    fun r18InTheMailFieldStartsAnR18ThreadOnlyWhereTheBoardTakesOne() = runTest {
        assertTrue(com.valoser.futacha.shared.network.aimoge.aimogeMailRequestsR18("r18"))
        assertTrue(com.valoser.futacha.shared.network.aimoge.aimogeMailRequestsR18("R-18"))
        assertTrue(com.valoser.futacha.shared.network.aimoge.aimogeMailRequestsR18("sage　R18"))
        assertTrue(!com.valoser.futacha.shared.network.aimoge.aimogeMailRequestsR18("r180"))
        assertTrue(!com.valoser.futacha.shared.network.aimoge.aimogeMailRequestsR18(""))
        policyJson = policy
        val limits = """{"activeThreads":3,"inputMode":"hours_minutes","durationHours":6,"minimumMinutes":30,"timeZone":"Asia/Tokyo","nextBoundaryAt":null,"allowR18ThreadCreation":%s}"""
        postBody = """{"threadId":"$WTHREAD","postId":"$OP_UUID","seq":0,"status":"public"}"""
        val r = repo(Memory(secrets(consented = true)))
        // A board that takes no R18 thread: refused before anything is posted.
        limitsJson = limits.replace("%s", "false")
        val refused = assertFailsWith<NetworkException> {
            withContext(Dispatchers.Default) { r.createThread(WBOARD, "", "r18", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) }
        }
        assertEquals(com.valoser.futacha.shared.repo.aimoge.AIMOGE_R18_NOT_ALLOWED_MESSAGE, refused.message)
        assertTrue(requests.none { it.encodedPath == "/threads/ai2" && it.method == "POST" })
        // A board that does: the thread is sent with R-18 pictures allowed.
        limitsJson = limits.replace("%s", "true")
        AimogePrompts.attachHost()
        try {
            val answerer = CoroutineScope(Dispatchers.Default).async {
                val (_, answer) = AimogePrompts.choice.filterNotNull().first()
                answer.complete(0)
            }
            withContext(Dispatchers.Default) { r.createThread(WBOARD, "", "r18", "", "本文", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) }
            answerer.await()
        } finally {
            AimogePrompts.detachHost()
        }
        val body = Json.parseToJsonElement(bodies[requests.indexOfLast { it.encodedPath == "/threads/ai2" }]).jsonObject
        val moderation = body["moderation"]!!.jsonObject
        assertEquals("off", (moderation["image"]!!.jsonObject["nsfw"] as JsonPrimitive).content)
        assertEquals("off", (moderation["text"]!!.jsonObject["sexual"] as JsonPrimitive).content)
        // Without r18 nothing about moderation is sent (the server's default).
        limitsJson = limits.replace("%s", "true")
        AimogePrompts.attachHost()
        try {
            val answerer = CoroutineScope(Dispatchers.Default).async {
                val (_, answer) = AimogePrompts.choice.filterNotNull().first()
                answer.complete(0)
            }
            withContext(Dispatchers.Default) { repo(Memory(secrets(consented = true))).createThread(WBOARD, "", "", "", "本文2", "", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(png, "a.png")), false) }
            answerer.await()
        } finally {
            AimogePrompts.detachHost()
        }
        val plain = Json.parseToJsonElement(bodies[requests.indexOfLast { it.encodedPath == "/threads/ai2" }]).jsonObject
        assertTrue("moderation" !in plain)
    }

    @Test
    fun deletingTheFirstPostOffersClosingTheThreadWithAConfirmation() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        withContext(Dispatchers.Default) { r.getThread(WBOARD, WTHREAD) }
        AimogePrompts.attachHost()
        try {
            val answerer = CoroutineScope(Dispatchers.Default).async {
                AimogePrompts.choice.filterNotNull().first().second.complete(0)
                val (request, answer) = AimogePrompts.current.filterNotNull().first()
                assertTrue(request is AimogePromptRequest.Confirm)
                answer.complete(true)
            }
            withContext(Dispatchers.Default) { r.deleteByUser(WBOARD, WTHREAD, "100493594", "", false) }
            answerer.await()
        } finally {
            AimogePrompts.detachHost()
        }
        val close = requests.single { it.encodedPath.endsWith("/close") }
        assertEquals("/threads/$WTHREAD/close", close.encodedPath)
        assertTrue(requests.none { it.method == "DELETE" }, "closing deletes nothing")
        assertEquals(listOf(AIMOGE_CLOSED_MESSAGE), AimogeNotices.queue.value.map { it.text })
    }

    /** What the first post's deletion offers, and what [pick] of it sends; the confirmation is answered [agreed]. */
    private suspend fun offeredFor(relay: String, pick: Int?, agreed: Boolean = true): List<String> {
        threadJson = AimogeFixtures.THREAD.replace("\"threadRelay\": null", "\"threadRelay\": $relay")
        check(relay == "null" || threadJson != AimogeFixtures.THREAD)
        val r = repo(Memory(secrets(consented = true)))
        withContext(Dispatchers.Default) { r.getThread(WBOARD, WTHREAD) }
        AimogePrompts.attachHost()
        try {
            val answerer = CoroutineScope(Dispatchers.Default).async {
                val (request, answer) = AimogePrompts.choice.filterNotNull().first()
                answer.complete(pick)
                if (pick == 2) AimogePrompts.current.filterNotNull().first().second.complete(agreed)
                request.options
            }
            val _ = runCatching { withContext(Dispatchers.Default) { r.deleteByUser(WBOARD, WTHREAD, "100493594", "", false) } }
            return answerer.await()
        } finally {
            AimogePrompts.detachHost()
        }
    }

    @Test
    fun theAutomaticNextThreadIsStoppedOnlyWhereOneMayStillComeAndOnlyWhenConfirmed() = runTest {
        val stop = com.valoser.futacha.shared.repo.aimoge.AIMOGE_STOP_RELAY_LABEL
        for (state in listOf("null", """{"enabled":true,"state":"CREATED"}""", """{"enabled":true,"state":"STOPPED"}""", """{"enabled":false,"state":"WAITING"}""")) {
            assertEquals(false, stop in offeredFor(state, pick = null), state)
        }
        val going = """{"enabled":true,"state":"WAITING"}"""
        assertEquals(stop, offeredFor(going, pick = 2, agreed = false).last())
        assertTrue(requests.none { it.encodedPath.endsWith("/relay/stop") }, "not agreed to")
        offeredFor(going, pick = 2)
        assertEquals("/threads/$WTHREAD/relay/stop", requests.single { it.encodedPath.endsWith("/relay/stop") }.encodedPath)
        assertEquals("""{"deleteKey":"$KEY"}""", bodies[requests.indexOfFirst { it.encodedPath.endsWith("/relay/stop") }])
        assertTrue(requests.none { it.method == "DELETE" || it.encodedPath.endsWith("/close") }, "nothing is closed or deleted")
        assertEquals(listOf(com.valoser.futacha.shared.repo.aimoge.AIMOGE_RELAY_STOPPED_MESSAGE), AimogeNotices.queue.value.map { it.text })
    }

    @Test
    fun anInterestIsSentForOneTimeAndReadOnlyWithTheConsent() = runTest {
        val at = kotlin.time.Instant.parse("2027-01-05T12:00:00Z")
        val event = "01a2b652-74c4-71dd-b1b6-8081a784ea6d"
        fun writer(consented: Boolean): AimogeWriteRepository {
            val http = client().http
            val auth = AimogeAuth(Memory(secrets(consented)), AimogeAuthApi(http), persistPending = true)
            return AimogeWriteRepository(AimogeWriteApi(http), { auth }, AimogeRequestLedger(Memory()), appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default))
        }
        withContext(Dispatchers.Default) {
            assertEquals(null, writer(consented = false).interestIn("ai2", event, at))
            assertEquals(AimogeActionOutcome.NeedsConsent, writer(consented = false).setInterest("ai2", event, at.toString(), true))
            assertTrue(requests.isEmpty(), "nothing goes out before the person agrees")
            val w = writer(consented = true)
            interestJson = """{"series":false,"occurrences":[{"startsAt":"2027-01-04T12:00:00Z","interested":false},{"startsAt":"2027-01-05T12:00:00.000Z","interested":true}]}"""
            assertEquals(true, w.interestIn("ai2", event, at))
            interestJson = """{"series":false,"occurrences":[]}"""
            assertEquals(null, w.interestIn("ai2", event, at), "a time the answer does not name is not known")
            assertEquals(AimogeActionOutcome.Done(), w.setInterest("ai2", event, at.toString(), true))
            assertEquals(AimogeActionOutcome.Done(), w.setInterest("ai2", event, at.toString(), false))
            assertEquals(listOf(true, false).map { """{"kind":"occurrence","occurrenceAt":"2027-01-05T12:00:00Z","enabled":$it}""" },
                requests.indices.filter { requests[it].method == "PUT" }.map { bodies[it] })
            for ((status, words) in listOf(404 to "イベントが見つかりませんでした", 409 to "興味ありの受付は終わっています")) {
                interestStatus = status
                assertEquals(words, (w.setInterest("ai2", event, at.toString(), true) as AimogeActionOutcome.Failed).message)
            }
        }
    }

    @Test
    fun closingIsNeverSentWithoutTheConfirmation() = runTest {
        val r = repo(Memory(secrets(consented = true)))
        withContext(Dispatchers.Default) { r.getThread(WBOARD, WTHREAD) }
        assertFailsWith<NetworkException> { withContext(Dispatchers.Default) { r.closeOwnThread(WBOARD, WTHREAD) } }
        assertTrue(requests.none { it.encodedPath.endsWith("/close") })
    }

    /**
     * Every write with every read of the kept approval failing in turn, and with all of them failing: the person is told
     * it could not be read. Told as "approve the app first", a person who had approved it was sent to approve it again.
     */
    @Test
    fun anApprovalThatCannotBeReadIsNeverTakenForNone() = runTest {
        val reason = com.valoser.futacha.shared.network.aimoge.AimogeReportReason.entries.first()
        val writes = mapOf<String, suspend (AimogeWriteRepository) -> Any?>(
            "reply" to { it.reply(AimogeReplyRequest("ai2", WTHREAD, "本文")) },
            "createThread" to { it.createThread(com.valoser.futacha.shared.network.aimoge.AimogeThreadRequest("ai2", "本文",
                com.valoser.futacha.shared.network.aimoge.AimogeAttachmentInput.from(pic(png, "a.png"),
                    com.valoser.futacha.shared.network.aimoge.AimogeAttachmentSource.FILE))) },
            "react" to { it.react("ai2", OP_UUID, com.valoser.futacha.shared.network.aimoge.AimogeReaction.SOUDANE) },
            "deleteOwn" to { it.deleteOwn("ai2", OP_UUID) },
            "votePoll" to { it.votePoll("ai2", OP_UUID, "o1") },
            "report" to { it.report("ai2", WTHREAD, 0, 0, reason) },
            "closeThread" to { it.closeThread("ai2", WTHREAD) },
            "resendRecorded" to { it.resendRecorded("ai2", WTHREAD) }
        )
        for ((name, write) in writes) {
            var failed = 0
            for (at in listOf(-1) + (1..4)) {
                val storage = Memory(secrets(consented = true))
                val writer = repo(storage).writerOverride!!
                storage.failsAt = at
                requests.clear(); bodies.clear()
                val outcome = withContext(Dispatchers.Default) { write(writer) }
                if (at == -1 || storage.reads >= at) failed++ else continue
                assertFalse("Needs" in "$outcome", "$name, read $at: $outcome")
                if (at == -1 && name != "resendRecorded") {
                    assertTrue("Refused" in "$outcome" && Regex("読み込め|読めません").containsMatchIn("$outcome"), "$name: $outcome")
                    assertTrue(requests.none { it.method != "GET" }, "$name was sent without the approval")
                }
            }
            assertTrue(failed >= 1, "$name: no read of the approval was made to fail")
        }
    }
}
