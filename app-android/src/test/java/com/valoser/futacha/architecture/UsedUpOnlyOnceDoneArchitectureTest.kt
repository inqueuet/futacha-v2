package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What is asked once (a command, a refresh after a post, a shared picture) is used up when what it stands for went
 * through, not when it began: a command run before the thread's rows were there told a thread full of text that it had
 * nothing to read, a refresh stopped half way left the own post out, and a shared picture whose form was left meanwhile
 * was nowhere.
 */
class UsedUpOnlyOnceDoneArchitectureTest {
    private val sources by lazy { ProductionCode.files.byName { blankCommentsAndStrings(it) } }
    private fun code(name: String) = sources.getValue(name)

    /** Every thread's effect that runs a command waits for what the command reads: its keys name the rows' readiness. */
    @Test fun aThreadsCommandWaitsForItsRows() {
        val effect = Regex("""LaunchedEffect\(\s*(?:[\w.]+\.)?AiCommandEffectKey\([^)]*\)([^{]*)\)\s*\{""")
        val running = sources.filterValues { "StartThreadReadAloud ->" in it }
            .mapValues { (_, text) -> effect.findAll(text).map { it.groupValues[1] }.toList() }.filterValues { it.isNotEmpty() }
        assertTrue("the threads' command effects were found: ${running.keys}", running.size >= 3)
        val early = running.filterValues { keys -> keys.none { Regex("""(?i)\bready\b|Ready\b""").containsMatchIn(it) } }.keys
        assertEquals("a thread's command that does not wait for its rows", emptySet<String>(), early)
    }

    /** An upload to あぷ小 is a send: while it runs, a link or a command waits as for a post, and does not cut it. */
    @Test fun everyUploadCountsAsASend() {
        // Where the call is made for another file's form, and the part itself.
        val reportedBy = mapOf("FtutterAppHosts.kt" to "FtutterPost.kt")
        val callers = sources.filter { (name, text) -> name != "ToshiakiUpsUpload.kt" && "uploadCompatUps(" in text }.keys
        assertTrue("found only $callers", callers.size >= 6)
        assertEquals(
            "forms whose upload is cut by a move", emptyList<String>(),
            callers.filterNot { "ReportPostingInFlight(" in code(reportedBy[it] ?: it) },
        )
        assertTrue("upsBusy" in Regex("""ReportPostingInFlight\([^)]*\)""").find(code("FtutterPost.kt"))!!.value)
        assertTrue("ReportPostingInFlight(upsUploadInProgress)" in code("ToshiakiPostScreen.kt"))
    }

    @Test fun theRefreshAfterAPostIsOverWhenItsLoadAnswered() {
        val screen = code("ToshiakiThreadScreen.kt")
        val asked = screen.indexOf("postRefreshRequested()")
        val done = screen.indexOf("onPostRefreshed()")
        assertTrue("asked at $asked, over at $done", asked in 0 until done)
        assertTrue("the load lies between the two", Regex("""afterPost\s*=\s*afterPost""").containsMatchIn(screen.substring(asked, done)))
        assertTrue("the look does not take the request", Regex("""postRefreshRequested\s*=\s*\{\s*tab\.key in pendingPostRefreshTabs\s*\}""").containsMatchIn(code("ToshiakiAppHosts.kt")))
    }

    /** A shared picture taken off the offer goes back however its taking ends, a cancel and one before the start included. */
    @Test fun aSharedPictureNotTakenIsOfferedAgainHoweverItsWorkEnds() {
        val form = code("ToshiakiPostScreen.kt")
        val put = Regex("""fun offerAgainUnlessTaken\(\)\s*\{\s*if \(!taken\)[^}]*putBack\(""")
        assertTrue(put.containsMatchIn(form))
        assertTrue(Regex("""if \(work == null\) offerAgainUnlessTaken\(\) else work\.invokeOnCompletion \{ offerAgainUnlessTaken\(\) \}""").containsMatchIn(form))
        assertEquals("a picture put back only when the work went to its end", 1, Regex("""\.putBack\(""").findAll(form).count())
    }

    /** What a refusal asks for can be done: a draft's picture that could not be read can be taken off. */
    @Test fun aPictureNamedButNotHeldCanBeTakenOff() {
        val command = code("ToshiakiPostScreen.kt").substringAfter("fun attachmentCommand(").take(600)
        assertTrue(command, Regex("""if \(attachment != null \|\| attachmentLocator != null\)""").containsMatchIn(command))
    }

    /** Text typed while the stored draft was read is joined after it, whichever way the read ended. */
    @Test fun typedTextIsJoinedAfterTheStoredOneOnEveryPath() {
        for (name in listOf("ToshiakiPostEffects.kt", "ToshiakiPostForm.kt")) assertTrue(name, "joinTypedAfterStored(" in code(name))
        assertTrue("mergeTypedWhileReading(" in code("FutachaDraftPersistence.kt"))
    }
}
