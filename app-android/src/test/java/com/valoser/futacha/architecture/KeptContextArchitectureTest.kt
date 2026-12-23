package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A class that keeps a `Context` keeps the application's (`= context.applicationContext`, or Hilt's
 * `@ApplicationContext`), or is listed in [GIVEN] with why it needs the one it was given. A class made with a screen's
 * context and kept past the screen kept the whole Activity: the on-device AI service kept the one it was made with and
 * was itself kept by a process-wide session, so every Activity it was made with stayed in memory.
 */
class KeptContextArchitectureTest {
    @Test fun aKeptContextIsTheApplications() {
        val kept = ProductionCode.files.flatMap { file -> keptContexts(file.text).map { "${file.nameWithExtension}#$it" } }
        assertTrue("kept contexts found: ${kept.size}", kept.isNotEmpty() || GIVEN.isEmpty())
        assertEquals("classes that keep the context they were given", emptySet<String>(), kept.toSet() - GIVEN.keys)
        assertEquals("classes listed that no longer keep one", emptySet<String>(), GIVEN.keys - kept.toSet())
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            private class AndroidOnDeviceAiService(
                private val context: Context?
            ) : OnDeviceAiService {
                fun x() = context?.applicationContext
            }
            class Store(@ApplicationContext private val context: Context)
            class Keeps(context: Context) {
                private val appContext: Context = context.applicationContext
            }
        """.trimIndent()
        assertEquals(listOf("AndroidOnDeviceAiService"), keptContexts(earlier))
    }

    private companion object {
        /** Classes that keep the context they were given, and why. */
        val GIVEN = mapOf(
            "ToshiakiShareLauncher.kt#ShareLauncher" to "starts the share sheet from the screen it belongs to, and lives with it",
            "SupportPurchase.kt#SupportPurchaseClient" to "the billing flow is started from the screen's Activity",
            "SavedHtmlViewerActivity.kt#SavedHtmlPageGuard" to "the viewer Activity's own guard, made and dropped with it",
        )

        private val KEPT = Regex(
            """(?:private |internal |protected )?(?:val|var) \w*[cC]ontext\s*:\s*(?:android\.content\.)?Context\??(?=\s*[,)\n])""",
        )

        /** The classes of [source] that keep, as a property, a `Context` they did not turn into the application's. */
        fun keptContexts(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return KEPT.findAll(code).mapNotNull { match ->
                // Hilt's application context, named on the parameter.
                if ("@ApplicationContext" in code.substring(maxOf(0, match.range.first - 40), match.range.first)) return@mapNotNull null
                Regex("""\bclass\s+(\w+)""").findAll(code.substring(0, match.range.first)).lastOrNull()?.groupValues?.get(1)
            }.distinct().toList()
        }
    }
}
