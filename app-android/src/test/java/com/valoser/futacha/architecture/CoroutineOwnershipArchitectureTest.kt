package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Two rules of who owns a coroutine's ending.
 *
 * A scope is made only as a property of a class, an object or a file (its owner ends it, or it lives as long as the
 * process): a scope made inside a function at each call (a close that joined two jobs, a session's close, a timed work)
 * was ended by no one, and its failures went to no one.
 *
 * A deferred that someone awaits and that a launched block completes is answered however that block ends: through
 * `launchAnswering`, or by an `invokeOnCompletion` of the job that completes it, or in a `finally` that cannot be
 * cancelled (inside `withContext(NonCancellable)`, or a launch whose context holds NonCancellable). Completed only on the
 * block's last line, a failure before it or a cancel of the scope (before the block began too) left every await waiting
 * for ever: the board store's choice, the history's choice, a repository's close, the browser's User-Agent.
 */
class CoroutineOwnershipArchitectureTest {
    @Test fun aScopeIsMadeOnlyAsAProperty() {
        val made = ProductionCode.files.flatMap { file ->
            scopesMadeInFunctions(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:$it" }
        }.filterNot { it.substringBefore(':') in KEPT_SCOPES }
        assertEquals("scopes made inside a function", emptyList<String>(), made)
        KEPT_SCOPES.keys.forEach { name -> assertTrue("$name still exists", ProductionCode.files.any { it.nameWithExtension == name }) }
    }

    @Test fun anAwaitedDeferredIsAnsweredHoweverItsLaunchedWorkEnds() {
        val open = ProductionCode.files.flatMap { file ->
            unansweredCompletions(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("deferreds completed only at the end of a launched block", emptyList<String>(), open)
    }

    @Test fun theRulesFindTheEarlierCode() {
        val closeAsync = """
            class Routing {
                fun closeAsync(): Job {
                    val jobs = listOf(a.closeAsync(), b.closeAsync())
                    return CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { jobs.joinAll() }
                }
            }
        """
        assertEquals(1, scopesMadeInFunctions(closeAsync).size)
        val owned = """
            private val closes = CoroutineScope(SupervisorJob())
            class Store { private val scope = kotlinx.coroutines.CoroutineScope(SupervisorJob()) ; fun f(s: CoroutineScope) {} }
            object Downloads { val controller = Controller(CoroutineScope(SupervisorJob())) }
        """
        assertEquals(emptyList<Int>(), scopesMadeInFunctions(owned))

        val choice = """
            class Routed {
                private val decided = CompletableDeferred<Route>()
                fun start(scope: CoroutineScope) { scope.launch { decided.complete(choose(compat())) } }
                suspend fun route() = decided.await()
            }
        """
        assertEquals(1, unansweredCompletions(choice).size)
        val answered = """
            class Routed {
                private val decided = CompletableDeferred<Route>()
                private val closed = CompletableDeferred<Unit>()
                private val token = CompletableDeferred<Int>()
                fun start(scope: CoroutineScope) { scope.launchAnswering(decided) { choose(compat()) } }
                fun close(scope: CoroutineScope) = scope.launch {
                    withContext(NonCancellable) { try { work() } finally { closed.complete(Unit) } }
                }
                fun race(scope: CoroutineScope) = scope.async { token.complete(1) }
                suspend fun route() = decided.await() to closed.await()
            }
        """
        assertEquals(emptyList<String>(), unansweredCompletions(answered))
    }

    /** Lines where a scope is made inside a function, a lambda or an initializer block. */
    private fun scopesMadeInFunctions(code: String): List<Int> =
        SCOPE_MADE.findAll(code).filter { made -> !atPropertyLevel(code, made.range.first) && !endedByItsMaker(code, made.range.first) }
            .map { made -> code.substring(0, made.range.first).count { it == '\n' } + 1 }.toList()

    /** A scope kept in a local `val` that the same block (an effect, a function) cancels: its maker ends it. */
    private fun endedByItsMaker(code: String, at: Int): Boolean {
        val lineStart = code.lastIndexOf('\n', at) + 1
        val name = Regex("""\bval\s+(\w+)\s*=\s*$""").find(code.substring(lineStart, at))?.groupValues?.get(1) ?: return false
        val opener = enclosingOpener(code, lineStart) ?: return false
        val body = block(code, opener)
        return Regex("""\b$name\s*\.\s*cancel\(""").containsMatchIn(code.substring(body.first, body.last))
    }

    /** [at] is in a property's initializer whose nearest enclosing block is a class, an object or the file. */
    private fun atPropertyLevel(code: String, at: Int): Boolean {
        val lineStart = code.lastIndexOf('\n', at) + 1
        val statementStart = maxOf(lineStart, code.lastIndexOf(';', at) + 1, code.lastIndexOf('{', at).let { if (it in lineStart until at) it + 1 else 0 })
        if (!PROPERTY.containsMatchIn(code.substring(statementStart, at))) return false
        val opener = enclosingOpener(code, statementStart) ?: return true
        val head = declarationHead(code, opener)
        return TYPE_HEAD.containsMatchIn(head) && !Regex("""\bfun\b""").containsMatchIn(head)
    }

    /** The declaration before the block opened at [opener], with what is inside its parentheses left out. */
    private fun declarationHead(code: String, opener: Int): String {
        val head = StringBuilder()
        var depth = 0
        var i = opener - 1
        while (i >= 0) {
            val c = code[i]
            when {
                c == ')' -> depth++
                c == '(' -> depth--
                depth == 0 && (c == '{' || c == '}' || c == ';') -> break
                depth == 0 -> head.append(c)
            }
            i--
        }
        return head.reverse().toString()
    }

    private fun enclosingOpener(code: String, at: Int): Int? {
        var depth = 0
        for (i in at - 1 downTo 0) {
            when (code[i]) { '}' -> depth++; '{' -> if (depth == 0) return i else depth-- }
        }
        return null
    }

    /** `name.complete(` inside a launch or async block, for a deferred that is awaited, answered in no other way. */
    private fun unansweredCompletions(code: String): List<String> {
        val deferreds = DEFERRED.findAll(code).map { it.groupValues[1] }.toSet()
            .filter { name -> Regex("""\b$name\s*\.\s*await\(""").containsMatchIn(code) && name !in KEPT_DEFERREDS }
        val launches = LAUNCH.findAll(code).map { block(code, it.range.last) to it.value }.toList()
        val onCompletion = Regex("""invokeOnCompletion\s*\{""").findAll(code).map { block(code, it.range.last) }.toList()
        // Scopes whose context holds NonCancellable: a launch on one cannot be cancelled either.
        val uncancellableScopes = Regex("""\bval\s+(\w+)\s*=\s*(?:kotlinx\.coroutines\.)?CoroutineScope\([^\n]*NonCancellable""")
            .findAll(code).map { it.groupValues[1] }.toSet()
        val uncancellable = Regex("""withContext\(\s*(kotlinx\.coroutines\.)?NonCancellable[^{]*\{""").findAll(code).map { block(code, it.range.last) }.toList() +
            LAUNCH.findAll(code).filter { launch ->
                launch.value.contains("NonCancellable") ||
                    Regex("""\b(\w+)\s*\.\s*$""").find(code.substring(maxOf(0, launch.range.first - 80), launch.range.first))?.groupValues?.get(1) in uncancellableScopes
            }.map { block(code, it.range.last) }.toList()
        val finallies = Regex("""\bfinally\s*\{""").findAll(code).map { block(code, it.range.last) }.toList()
        return deferreds.flatMap { name ->
            val answeredOnCompletion = onCompletion.any { range ->
                Regex("""\b$name\s*\.\s*complete(Exceptionally)?\(""").containsMatchIn(code.substring(range.first, range.last))
            }
            Regex("""\b$name\s*\.\s*complete\(""").findAll(code).map { it.range.first }
                .filter { at -> launches.any { at in it.first } }
                .filterNot { answeredOnCompletion }
                .filterNot { at -> finallies.any { at in it } && uncancellable.any { at in it } }
                .map { at -> "$name at line ${code.substring(0, at).count { it == '\n' } + 1}" }
                .toList()
        }
    }

    private fun block(code: String, open: Int): IntRange {
        var depth = 0
        for (at in open until code.length) {
            when (code[at]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return open..at } }
        }
        return open until code.length
    }

    private companion object {
        val SCOPE_MADE = Regex("""(?<![\w.])(kotlinx\.coroutines\.)?CoroutineScope\(""")
        val PROPERTY = Regex("""\b(val|var)\s+\w+(\s*:\s*[\w.<>?, ]+)?\s*=""")
        val TYPE_HEAD = Regex("""\b(class|object|interface)\b""")
        val DEFERRED = Regex("""\b(?:val|var)\s+(\w+)\s*(?::\s*(?:kotlinx\.coroutines\.)?CompletableDeferred<[^=\n]*>)?\s*=\s*(?:kotlinx\.coroutines\.)?CompletableDeferred\b""")
        val LAUNCH = Regex("""\b(?:launch|async)\s*(?:\([^)]*\))?\s*\{""")

        /** Scopes made in a function on purpose, with why. */
        val KEPT_SCOPES = mapOf(
            "AppScopeModule.kt" to "the app's scope, made once by the dependency graph's provider (a singleton), ended with the process",
            "HistoryRefresher.kt" to "the refresh's auto-saves, a child of the refresh's own job, cancelled and joined in the refresh's finally",
        )

        /** Deferreds completed in a launched block on purpose, by name, with why. */
        val KEPT_DEFERREDS = mapOf(
            "headersOwner" to "the hedged requests' first-wins token: read only once completed, the wait loop ends when every request has",
        )
    }
}
