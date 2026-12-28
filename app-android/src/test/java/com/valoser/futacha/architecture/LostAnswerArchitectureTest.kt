package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every POST to another site is listed with what a lost answer means. One that leaves something there (a post, an upload)
 * tells a lost answer as "may have been taken" through its own type, never as a plain failure that invites a resend. Before,
 * an upload to あぷ小 whose answer was lost (the connection cut after sending) was told as a failure, and sending again made
 * a second file. A new POST fails here until it is listed.
 */
class LostAnswerArchitectureTest {
    private val post = Regex("""\bHttpMethodName\.POST\b""")

    /** A POST that leaves something on the site, with the type that tells its lost answer. */
    private val leavesSomething = mapOf(
        "HttpBoardApiPostExecutionSupport.kt" to "PostResultUnknownException",
        "AimogeWrite.kt" to "AimogeWriteOutcome.Unconfirmed",
        "ToshiakiUpsUpload.kt" to "UpsUploadResultUnknown",
    )

    /** A POST whose repeat changes nothing, with why: a lost answer may be told as a failure. */
    private val safeToRepeat = mapOf(
        "HttpBoardApiActionExecutionSupport.kt" to "del, delete and そうだね: the site counts each once, so a repeat changes nothing",
        "FutaboardApi.kt" to "ふたボード's delete: a post goes once, and a lost answer is told as not known; its posts go through the shared sender above",
        "FutaboardSearch.kt" to "ふたボード's post search: its form is a POST, and it changes nothing there",
        "ArchiveReportWorker.kt" to "asks an archive to keep a thread it keeps once",
        "ToshiakiExternalArchiveLinks.kt" to "asks an archive to keep a thread it keeps once",
        "ToshiakiImageSearch.kt" to "a search: only asks",
        "AimogeAuthApi.kt" to "a sign-in exchange: only asks",
        "OpenAiService.kt" to "a question to the model: only asks",
    )

    @Test fun everyPostIsListedWithWhatALostAnswerMeans() {
        val posts = ProductionCode.files
            .filter { post.containsMatchIn(AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(it.text)) }
            .map { it.nameWithExtension }
        assertEquals("POSTs: list a new one, or remove one gone", (leavesSomething.keys + safeToRepeat.keys).sorted(), posts.sorted())
        for ((name, type) in leavesSomething) {
            val text = ProductionCode.files.single { it.nameWithExtension == name }.text
            assertTrue("$name leaves something but never tells a lost answer by $type", Regex("""\b${Regex.escape(type)}\(""").containsMatchIn(text))
        }
    }

    @Test fun theRuleFindsTheEarlierCode() {
        // The upload threw a plain error for a lost answer: no use of the type.
        val earlier = """
            val responseBody = readResponseBody { client.execute(HttpRequestSpec(HttpMethodName.POST, TOSHIAKI_UPS_ENDPOINT)) { r -> r } }
            error("${'$'}failure\n${'$'}TOSHIAKI_UPS_MAY_HAVE_BEEN_ACCEPTED")
        """.trimIndent()
        assertTrue(post.containsMatchIn(earlier))
        assertTrue(!Regex("""\bUpsUploadResultUnknown\(""").containsMatchIn(earlier))
    }
}
