package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The paths that hold secrets (cookies, keys, the app lock's hash, the あいもげ approval) log no exception text: a
 * parser's message quotes what it read ("JSON input: ..." from kotlinx.serialization, and the values before it on other
 * lines), and so do its causes and its stack trace. The cookie file's parse failure logged its message, so a damaged
 * cookie file went to logcat and error_log.txt. Such a path logs with `Logger.secretFailure` (a fixed operation name and
 * the kind of failure), and never with a message, a cause, a stack or a throwable, nor through `Log`, `println` or
 * `printStackTrace`.
 *
 * The paths are found by their names (cookies, keys, credentials, the app lock, the あいもげ approval, the AI connection),
 * plus the table of files that hold such values under other names; the list below names what that must find, so a
 * renamed file cannot empty it.
 */
class SecretLogArchitectureTest {
    private val modules = listOf("shared", "app-android", "app-wear", "core-wearable", "ai-ort")

    private val files by lazy {
        modules.flatMap { Konsist.scopeFromProduction(moduleName = it, sourceSetName = "main").files }
    }

    private val secretName = Regex("""Cookie|Secret|Keystore|KeyStore|Pbkdf2|Credential|Auth|AppLock|ConnectionStore|ApiKey""")

    /** Files that hold secrets under other names: the Futaba hop sets and reads the cookie headers. */
    private val alsoSecret = setOf("FutabaHopInterceptor.kt")

    /** Files the search must find, at least (2026-12-14). */
    private val mustBeFound = setOf(
        "PersistentCookieStorage.kt", "PersistentCookieSnapshotSupport.kt", "PersistentCookieTransactionSupport.kt", "SetCookie.kt",
        "FutabaHopInterceptor.kt", "CookieManagementSupport.kt", "AimogeAuth.kt", "AiConnectionStore.kt", "AppLockPbkdf2Support.kt",
    )

    private val logCall = Regex("""\bLogger\.(e|w|i|d)\s*\(""")
    private val plainLog = Regex("""\b(Log\.(e|w|i|d|v|wtf)\s*\(|println\s*\(|printStackTrace\s*\()""")
    /** Exception text in a log call's arguments: a message, a cause, a stack, or the exception itself put in the text. */
    private val exceptionText = Regex(
        """\.(message|localizedMessage|cause|stackTrace|stackTraceToString)\b|\$\{?(e|error|failure|throwable|t|cause|exception|it)\b(?!::)"""
    )

    private val secretFiles by lazy { files.filter { secretName.containsMatchIn(it.name) || it.nameWithExtension in alsoSecret } }

    @Test fun theSecretPathsAreFound() {
        val found = secretFiles.map { it.nameWithExtension }.toSet()
        assertTrue("found: $found", found.containsAll(mustBeFound))
    }

    @Test fun theSecretPathsLogNoExceptionText() {
        val found = secretFiles.flatMap { file -> findings(file.nameWithExtension, file.text) }
        assertEquals("exception text logged on a path that holds secrets (use Logger.secretFailure)", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            fun parse() {
                try { decode() } catch (error: SerializationException) {
                    Logger.e(logTag, "Failed to parse cookie file at '${'$'}path': ${'$'}{error.message}")
                }
                fileSystem.writeString(path, content).onFailure { error ->
                    Logger.e(logTag, "Failed to save cookie file", error)
                }
                Logger.w(tag, "Failed: ${'$'}error")
                Log.w(tag, "x")
                Logger.secretFailure(tag, "Parsing the cookie file", error)
                Logger.w(tag, "Failed (${'$'}{error::class.simpleName})")
            }
        """.trimIndent()
        assertEquals(4, findings("Earlier.kt", earlier).size)
    }

    /** "name:line" of each log call with exception text, a throwable, or a plain log. */
    private fun findings(name: String, text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        fun line(at: Int) = "$name:${code.substring(0, at).count { it == '\n' } + 1}"
        val calls = logCall.findAll(code).mapNotNull { call ->
            val open = call.range.last
            val close = closingParenthesis(code, open) ?: return@mapNotNull line(call.range.first)
            val arguments = text.substring(open + 1, close)
            val throwableArgument = topLevelCommas(code.substring(open + 1, close)) >= 2
            if (throwableArgument || exceptionText.containsMatchIn(arguments)) line(call.range.first) else null
        }
        return (calls + plainLog.findAll(code).map { line(it.range.first) }).toList()
    }

    private fun closingParenthesis(code: String, open: Int): Int? {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return i
            }
        }
        return null
    }

    private fun topLevelCommas(arguments: String): Int {
        var depth = 0
        var commas = 0
        arguments.forEach { c ->
            when (c) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                ',' -> if (depth == 0) commas++
            }
        }
        return commas
    }
}
