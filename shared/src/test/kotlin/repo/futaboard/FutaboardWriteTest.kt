package com.valoser.futacha.shared.repo.futaboard

import com.valoser.futacha.shared.network.ActionRefusedException
import com.valoser.futacha.shared.network.ActionResultUnknownException
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.PostResultUnknownException
import com.valoser.futacha.shared.network.aimoge.AimogePromptRequest
import com.valoser.futacha.shared.network.aimoge.AimogePrompts
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every write to ふたボード against each way it can be answered: taken, refused, wanting the site's check, not known. All on a fake server. */
@RunWith(RobolectricTestRunner::class)
class FutaboardWriteTest {
    private val picture = SanitizedAttachment.forTest(ImageData(byteArrayOf(1, 2, 3), "絵.png"))
    private suspend fun FutaboardRepository.reply(board: String = FUTABOARD_MAY, attachment: SanitizedAttachment? = picture) =
        replyToThread(board, "11435", "名", "sage", "題", "本文", "key12345", attachment, textOnly = attachment == null)

    private val writes: Map<String, suspend (FutaboardRepository) -> String?> = mapOf(
        "reply" to { it.reply() },
        "thread" to { it.createThread(FUTABOARD_MAY, "", "", "題", "本文", "key12345", null, true) },
        "vote" to { it.voteSaidaneResponse(FUTABOARD_MAY, "11435", "11436") },
        "del" to { it.requestDeletionResponse(FUTABOARD_MAY, "11435", "11436", "110") },
        "delete" to { it.deleteByUserResponse(FUTABOARD_MAY, "11435", "11436", "key12345", imageOnly = true) },
    )
    private fun isPost(name: String) = name == "reply" || name == "thread"
    private fun taken(name: String) = when (name) {
        "reply", "thread" -> FutaboardAnswers.TAKEN
        "vote" -> "13"
        "del" -> "ok"
        else -> "<html><body>1件処理しました</body></html>"
    }

    private fun site(header: String? = null, answer: suspend FakeHttpScope.(FakeRequest) -> FakeResponse) = FutaboardUnderTest(header, answer)

    /** Runs [write] with a screen that answers each question from [answers]; the questions asked. */
    private fun answering(vararg answers: Boolean, write: suspend () -> Unit): List<AimogePromptRequest> = runBlocking {
        val asked = mutableListOf<AimogePromptRequest>()
        AimogePrompts.attachHost()
        try {
            val running = async { runCatching { write() } }
            while (!running.isCompleted) {
                AimogePrompts.current.value?.let { (request, answer) ->
                    if (!answer.isCompleted) { asked += request; val _ = answer.complete(answers[asked.size - 1]) }
                }
                delay(2)
            }
            running.await().getOrThrow()
        } finally {
            AimogePrompts.detachHost()
        }
        asked
    }

    @Test fun eachWriteIsSentOnceInTheSitesOwnForm() {
        for ((name, write) in writes) site { respond(taken(name)) }.use { site ->
            val text = runBlocking { write(site.repository) }
            val request = site.fake.requests.single()
            when (name) {
                "reply" -> {
                    assertNull(text, "the answer does not name the reply")
                    assertEquals("POST https://board.futakuro.com/may/futaba.php", "${request.method} ${request.url}")
                    for (part in listOf("mode" to "regist", "resto" to "11435", "name" to "名", "email" to "sage", "sub" to "題", "com" to "本文", "pwd" to "key12345")) {
                        assertTrue(Regex("name=\"?${part.first}\"?[^\\n]*(\\r\\n[^\\r\\n]+)*\\r\\n\\r\\n${part.second}\\r\\n").containsMatchIn(request.bodyText), "${part.first}: ${request.bodyText}")
                    }
                    assertTrue("upfile" in request.bodyText && "image/png" in request.bodyText)
                    assertFalse("textonly" in request.bodyText)
                }
                "thread" -> {
                    assertEquals("700", text)
                    assertFalse("resto" in request.bodyText)
                    assertTrue("textonly" in request.bodyText)
                }
                "vote" -> { assertEquals("13", text); assertEquals("GET https://board.futakuro.com/may/sd.php?no=11436", "${request.method} ${request.url}") }
                "del" -> assertEquals("GET https://board.futakuro.com/may/abuse.php?postNo=11436&mode=direct", "${request.method} ${request.url}")
                "delete" -> assertEquals("mode=delete&edit%5B%5D=11436&pwd=key12345&imageonly=on", request.bodyText)
            }
        }
    }

    @Test fun theImgBoardIsSentNoNameAndNoTitle() = site { respond(FutaboardAnswers.TAKEN) }.use { site ->
        runBlocking { val _ = site.repository.reply(FUTABOARD_IMG) }
        val body = site.fake.requests.single().bodyText
        assertFalse(Regex("name=\"?(name|sub)\"?\\r").containsMatchIn(body), body)
        val limits = runBlocking { site.repository.getPostingCapabilities(FUTABOARD_IMG, null) }
        assertFalse(limits.nameAllowed || limits.subjectAllowed)
    }

    @Test fun aPictureTheSiteDoesNotTakeIsNotSent() = site { respond(FutaboardAnswers.TAKEN) }.use { site ->
        for (bad in listOf(ImageData(byteArrayOf(1), "a.webp"), ImageData(ByteArray(8_192_001), "a.png"))) {
            assertFailsWith<Exception> { runBlocking { val _ = site.repository.reply(attachment = SanitizedAttachment.forTest(bad)) } }
        }
        assertTrue(site.fake.requests.isEmpty())
    }

    /** What each answer means. Nothing is sent a second time for any of them. */
    @Test fun aRefusalAndAResultNotKnownAreToldApart() {
        /** Each answer, and whether it leaves the result unknown. */
        val answers: List<Triple<String, Boolean, FakeHttpScope.() -> FakeResponse>> = listOf(
            Triple("the site's own refusal", false) { respond(FutaboardAnswers.REFUSED) },
            Triple("403", false) { respond("だめです", 403) },
            Triple("502", true) { respond("bad gateway", 502) },
            Triple("empty", true) { respond("") },
            Triple("cut off", true) { fail(IOException("reset")) },
        )
        var tried = 0
        for ((name, write) in writes) for ((what, unknownThen, answer) in answers) site { answer() }.use { site ->
            val error = assertFailsWith<NetworkException>("$name $what") { runBlocking { val _ = write(site.repository) } }
            val unknown = error is ActionResultUnknownException || error is PostResultUnknownException
            assertEquals(unknownThen, unknown, "$name, $what: $error")
            if (!unknown && !isPost(name)) assertTrue(error is ActionRefusedException, "$name, $what: $error")
            assertEquals(1, site.fake.requests.size, "$name, $what was sent again")
            tried++
        }
        assertEquals(writes.size * answers.size, tried)
    }

    /** The post was taken and only the page after it failed: never a refusal, or the person sends it again. */
    @Test fun aPageThatFailsAfterThePostWasTakenIsNoRefusal() {
        for (status in listOf(200, 404, 503)) site { request ->
            if (request.method == "POST") respond("", 302, mapOf("Location" to "/may/res/700.htm")) else respond("", status)
        }.use { site ->
            assertEquals("700", runBlocking { writes.getValue("thread")(site.repository) }, "$status")
            assertEquals(1, site.fake.requests.count { it.method == "POST" })
        }
        site { request -> if (request.method == "POST") respond("", 302, mapOf("Location" to "/may/futaba.htm")) else respond("", 404) }.use { site ->
            for (name in listOf("reply", "delete")) {
                val error = assertFailsWith<NetworkException> { runBlocking { val _ = writes.getValue(name)(site.repository) } }
                assertTrue(error is PostResultUnknownException || error is ActionResultUnknownException, "$name: $error")
            }
        }
    }

    private fun wantsCheck(name: String) = if (name == "del") "captcha" else FutaboardAnswers.CHECK_WANTED

    @Test fun theCheckPassedInTheAppsPageIsCarriedAndTheWriteSentOnceMore() {
        for ((name, write) in writes.filterKeys { it != "del" }) site { request ->
            if (request.header("Cookie").orEmpty().contains("cf_pass=yes")) respond(taken(name)) else respond(wantsCheck(name))
        }.use { site ->
            val asked = answering(true) {
                site.webView.header = null
                val running = write
                // The person passes the check in the page: the WebView then holds its cookie.
                passWhenAsked(site) { val _ = running(site.repository) }
            }
            assertEquals(listOf<AimogePromptRequest>(AimogePromptRequest.FutaboardCheck("https://board.futakuro.com/captcha_gate.php")), asked, name)
            assertEquals(2, site.fake.requests.size, name)
            // Another write carries it too, with no question, and the app's own jar never takes it.
            runBlocking { val _ = write(site.repository) }
            assertEquals(3, site.fake.requests.size, name)
            assertTrue(runBlocking { site.storage.listCookies() }.none { it.name == "cf_pass" })
        }
    }

    private suspend fun passWhenAsked(site: FutaboardUnderTest, write: suspend () -> Unit) = kotlinx.coroutines.coroutineScope {
        val watching = async { while (AimogePrompts.current.value == null) kotlinx.coroutines.yield(); site.webView.header = "cf_pass=yes; other=1" }
        try { write() } finally { watching.cancel() }
    }

    @Test fun aCheckNotPassedSendsNothingMore() {
        for ((name, write) in writes) {
            site { respond(wantsCheck(name)) }.use { site ->
                val error = assertFailsWith<NetworkException> { val _ = answering(false) { val _ = write(site.repository) } }
                assertEquals(FUTABOARD_CHECK_NOT_PASSED_MESSAGE, error.message, name)
                assertEquals(1, site.fake.requests.size, name)
            }
            // No screen to ask on: nothing is asked and nothing more is sent.
            site { respond(wantsCheck(name)) }.use { site ->
                assertFailsWith<NetworkException> { runBlocking { val _ = write(site.repository) } }
                assertEquals(1, site.fake.requests.size, name)
            }
            // Said to be passed, but the site still refuses: asked once, sent twice, then told.
            if (name != "del") site { respond(wantsCheck(name)) }.use { site ->
                assertFailsWith<NetworkException> { val _ = answering(true) { val _ = write(site.repository) } }
                assertEquals(2, site.fake.requests.size, name)
            }
        }
    }

    /** The site's own del page sends the del: the app sends no second one after it. */
    @Test fun theDelOfTheSitesPageIsNotSentAgain() = site { respond("captcha") }.use { site ->
        val asked = answering(true) { val _ = writes.getValue("del")(site.repository) }
        assertEquals(listOf<AimogePromptRequest>(AimogePromptRequest.FutaboardCheck("https://board.futakuro.com/may/abuse.php?postNo=11436")), asked)
        assertEquals(1, site.fake.requests.size)
    }

    @Test fun aWebViewThatCannotBeReadDoesNotStopTheWrite() = site { respond("13") }.use { site ->
        site.webView.failing = true
        assertEquals("13", runBlocking { writes.getValue("vote")(site.repository) })
    }

    @Test fun theCookieGoesToTheSiteAloneAndNeverToWhereItLeadsOn() = site("cf_pass=yes") { request ->
        if (request.host == "board.futakuro.com") respond("", 302, mapOf("Location" to "https://elsewhere.example/x")) else respond("x")
    }.use { site ->
        assertFailsWith<NetworkException> { runBlocking { val _ = writes.getValue("vote")(site.repository) } }
        for (request in site.fake.requests) assertEquals(request.host == "board.futakuro.com", request.header("Cookie").orEmpty().contains("cf_pass"), request.url)
    }
}
