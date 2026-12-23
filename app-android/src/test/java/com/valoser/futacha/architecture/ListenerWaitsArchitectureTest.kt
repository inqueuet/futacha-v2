package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A data-layer listener service waits, within a limit, for the work its callbacks start: the system may freeze or end
 * the process once a callback returns. The watch's service left the alert, the hiding of the titles under the phone's
 * lock and the reply to the phone running after it returned. So a listener service throws no result away (`val _ =`, the
 * way past the compiler's check that a result is read), leaves no Play services task to a listener, and launches nothing
 * to run on after it returns. The work it starts answers a `Job` the compiler makes it read (the watch's alert notifier,
 * the snapshot store's hiding of titles).
 */
class ListenerWaitsArchitectureTest {
    @Test fun aListenerServiceWaitsForTheWorkItStarts() {
        val services = ProductionCode.files.filter { LISTENER.containsMatchIn(it.text) }
        assertTrue("the listener services were found: ${services.map { it.nameWithExtension }}", services.size >= 2)
        val found = services.flatMap { file -> unwaited(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("work a listener service leaves running when it returns", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            class WatchDataLayerListenerService : WearableListenerService() {
                private fun tellThePhoneItShows(appContext: Context, phoneNodeId: String, alertId: String) {
                    val _ = Wearable.getMessageClient(appContext).sendMessage(phoneNodeId, PATH, alertId.encodeToByteArray())
                        .addOnFailureListener { WearLog.failure(TAG, "Telling the phone the alert shows", it) }
                }
            }
        """.trimIndent()
        assertEquals(2, unwaited(earlier).size)
    }

    private companion object {
        val LISTENER = Regex("""class\s+\w+\s*(?:@Inject\s+constructor\s*)?(?:\([^)]*\))?\s*:\s*WearableListenerService\(""")
        private val UNWAITED = listOf(
            Regex("""\bval\s+_\s*=""") to "a result thrown away",
            Regex("""\.addOn(?:Success|Failure|Complete|Canceled)Listener\s*[({]""") to "a task left to a listener",
            Regex("""\b(?:\w*[sS]cope|GlobalScope)\.launch\b""") to "work launched to run on",
        )

        fun unwaited(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return UNWAITED.flatMap { (pattern, what) ->
                pattern.findAll(code).map { "$what at line ${code.substring(0, it.range.first).count { c -> c == '\n' } + 1}" }
            }
        }
    }
}
