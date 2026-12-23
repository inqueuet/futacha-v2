package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.ext.list.functions
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `runCatching` catches every Throwable, the cancellation of the coroutine it runs in too: a call that can suspend inside
 * it turns a cancel into a failed `Result`, and the work after it goes on as if it had only failed (a cancelled save
 * goes on to its clean-up, a cancelled screen's read writes its fallback). A call that can suspend is caught with
 * `runSuspendCatchingPreservingCancellation` (or `resultCatching`), which hands the cancel on. A block with no such call
 * (a pure decode) may stay.
 *
 * A call can suspend when its name is that of a suspend function of the app's code or of kotlinx.coroutines and of no
 * plain function, or when it is made on a value whose declared type (`name: Type` in the file) has a suspend function of
 * that name: `backend.get(key)` on an `AiAnalysisCacheBackend` suspends although `get` is also a plain name. Before, such
 * names were left to review, and the analysis cache's reads and writes turned a cancel into a miss.
 */
class CancellationCatchArchitectureTest {
    private val files get() = ProductionCode.files

    /** kotlinx.coroutines' own suspend calls the app makes (names no plain function of the app or the libraries has). */
    private val coroutineCalls = setOf(
        "withContext", "delay", "await", "awaitAll", "joinAll", "withTimeout", "withTimeoutOrNull", "withLock", "receive",
        "suspendCancellableCoroutine", "suspendCoroutine", "awaitCancellation", "coroutineScope", "supervisorScope",
        "runInterruptible", "cancelAndJoin", "outsideCall", "outsideWork", "outsideRead",
    )

    /**
     * Names of the app's suspend functions that no plain function shares, in the app or in what the app calls on files,
     * streams and collections (`exists`, `delete`, `close`, `read` and the like are both): those are told apart by
     * receiver only, which a text cannot see.
     */
    private val suspendNames by lazy {
        val all = files.flatMap { it.functions(includeNested = true, includeLocal = true) }
        val isSuspend = { f: com.lemonappdev.konsist.api.declaration.KoFunctionDeclaration ->
            Regex("""\bsuspend\b""").containsMatchIn(f.text.substringBefore("fun "))
        }
        val plain = all.filterNot(isSuspend).map { it.name }.toSet() + plainLibraryNames
        all.filter(isSuspend).map { it.name }.filter { it !in plain }.toSet() + coroutineCalls
    }

    /**
     * "package.Type.name" of every suspend function declared in the body of a class, interface or object of the app. A
     * call's receiver type is resolved as Kotlin does: an explicit import, else the file's own package, else a wildcard
     * import of one of the app's packages. A type of a library (okio's FileSystem, even through `import okio.*`) never
     * resolves to the app's type of the same name.
     */
    private val suspendMembers by lazy { files.flatMap { suspendMembersOf(it.text) }.toSet() }

    private fun packageOf(text: String) = Regex("""(?m)^package\s+([\w.]+)""").find(text)?.groupValues?.get(1).orEmpty()

    private fun suspendMembersOf(text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        val pkg = packageOf(text)
        return Regex("""\b(?:class|interface|object)\s+(\w+)""").findAll(code).flatMap { m ->
            var at = m.range.last + 1
            while (at < code.length && code[at].isWhitespace()) at++
            if (at < code.length && code[at] == '<') at = closing(code, at, '<', '>') + 1
            while (at < code.length && code[at].isWhitespace()) at++
            if (at < code.length && code[at] == '(') at = closing(code, at, '(', ')') + 1
            val open = code.indexOf('{', at)
            if (open < 0 || !Regex("""^[\s\w:<>,.()?*@]*$""").matches(code.substring(at, open))) return@flatMap emptySequence()
            Regex("""\bsuspend\s+fun\s+(?:<[^>]*>\s*)?(\w+)""").findAll(code.substring(open, closing(code, open, '{', '}')))
                .map { "$pkg.${m.groupValues[1]}.${it.groupValues[1]}" }
        }.toList()
    }

    private fun closing(code: String, open: Int, start: Char, end: Char): Int {
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == start) depth++
            if (code[i] == end && --depth == 0) return i
        }
        return code.length - 1
    }

    /**
     * The declared types of the names in a file (`name: Type` for properties and parameters, `val name = Type(`), each
     * as the qualified names it may be: its explicit import, or the file's package and the app's wildcard imports.
     */
    private fun typesOf(text: String, code: String): Map<String, List<String>> {
        val imports = Regex("""(?m)^import\s+([\w.]+)\.(\w+)\s*$""").findAll(text).associate { it.groupValues[2] to it.groupValues[1] }
        val appWildcards = Regex("""(?m)^import\s+(com\.valoser\.futacha[\w.]*)\.\*\s*$""").findAll(text).map { it.groupValues[1] }.toList()
        val packages = listOf(packageOf(text)) + appWildcards
        val types = HashMap<String, String>()
        Regex("""\b(\w+)\s*:\s*([A-Z]\w*)""").findAll(code).forEach { types.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        Regex("""\b(?:val|var)\s+(\w+)\s*=\s*([A-Z]\w*)\s*\(""").findAll(code).forEach { types.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        return types.mapValues { (_, type) -> imports[type]?.let { listOf("$it.$type") } ?: packages.map { "$it.$type" } }
    }

    private val plainLibraryNames = setOf(
        "exists", "delete", "close", "read", "write", "get", "set", "put", "remove", "first", "single", "toList", "join",
        "collect", "emit", "send", "use", "let", "run", "apply", "also", "load", "save", "open", "copy", "list", "clear",
        "add", "contains", "invoke", "start", "stop", "cancel", "length", "flush", "sync", "decode", "encode", "parse",
        "readText", "writeText", "readBytes", "writeBytes", "listFiles", "mkdirs", "renameTo", "createNewFile", "query",
        "insert", "update", "commit", "apply", "execute", "submit", "isActive", "lookup", "resolve", "next", "build",
        // CompletableDeferred, TextToSpeech, kotlin.io, BiometricPrompt, Okio and AudioTrack's plain calls of the same names.
        "complete", "speak", "deleteRecursively", "authenticate", "metadata", "verify", "play", "pause",
    )

    /** Blocks that run in a coroutine of their own (or none): a cancel of the one around them does not reach in. */
    private val ownCoroutine = Regex("""(?<![\w.])(?:kotlinx\.coroutines\.)?(runBlocking|launch|async)\s*(\([^()]*\))?\s*\{""")

    @Test fun theSuspendNamesAreFound() {
        assertTrue("suspend functions found: ${suspendNames.size}", suspendNames.size > 300)
    }

    @Test fun noCallThatCanSuspendIsCaughtByRunCatching() {
        val found = files.flatMap { file -> findings(file.nameWithExtension, file.text, suspendNames, suspendMembers) }
        assertEquals("runCatching around a call that can suspend (it swallows the cancel)", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            override suspend fun delete(key: String): Result<Unit> = withContext(Dispatchers.IO) {
                runCatching { check(isInstalled()); outsideCall { remove(key) } }
            }
            fun decode(text: String) = runCatching { json.decodeFromString(serializer, text) }.getOrNull()
            suspend fun handled() = runCatching { outsideCall { remove("k") } }.onFailure { made?.close(); if (it is CancellationException) throw it }
        """.trimIndent()
        assertEquals(listOf("Earlier.kt:2"), findings("Earlier.kt", earlier, setOf("outsideCall")))
    }

    @Test fun theRuleFindsACallOnATypedValueWhoseNameIsAlsoPlain() {
        val backend = """
            package com.valoser.futacha.shared.ai
            internal interface AiAnalysisCacheBackend {
                suspend fun get(key: String): AiCachedResult?
                suspend fun put(key: String, entry: AiCachedResult, maxEntries: Int)
            }
        """.trimIndent()
        val earlier = """
            package com.valoser.futacha.shared.ai
            internal class OpenAiAnalysisCache(private val nowMillis: () -> Long = { 0L }) {
                private val backend: AiAnalysisCacheBackend by lazy { InMemory() }
                private val names: Map<String, String> = emptyMap()
                suspend fun get(key: String) = runCatching { backend.get(key) }.getOrNull()
                suspend fun put(key: String) { val _ = runCatching { backend.put(key, entry, 1) } }
                fun plain(key: String) = runCatching { names.get(key) }.getOrNull()
            }
        """.trimIndent()
        val appFileSystem = setOf("com.valoser.futacha.shared.util.FileSystem.delete")
        for (line in listOf("import okio.FileSystem", "import okio.*")) {
            val okio = """
                package com.valoser.futacha.shared.audio
                $line
                fun clean(fileSystem: FileSystem) { val _ = runCatching { fileSystem.delete(path) } }
            """.trimIndent()
            assertEquals(line, emptyList<String>(), findings("Okio.kt", okio, emptySet(), appFileSystem))
        }
        val app = """
            package com.valoser.futacha.shared.audio
            import com.valoser.futacha.shared.util.*
            fun clean(fileSystem: FileSystem) { val _ = runCatching { fileSystem.delete(path) } }
        """.trimIndent()
        assertEquals(listOf("App.kt:3"), findings("App.kt", app, emptySet(), appFileSystem))
        val members = suspendMembersOf(backend)
        assertEquals(listOf("com.valoser.futacha.shared.ai.AiAnalysisCacheBackend.get", "com.valoser.futacha.shared.ai.AiAnalysisCacheBackend.put"), members)
        assertEquals(listOf("Earlier.kt:5", "Earlier.kt:6"), findings("Earlier.kt", earlier, emptySet(), members.toSet()))
    }

    /**
     * The failure is handled at once by a handler that throws a cancel on (`.onFailure { ...; if (it is
     * CancellationException) throw it }`, or the same in `.getOrElse`): the cancel is not swallowed, and what the handler
     * cleans up first (closing what the block made) still runs for it.
     */
    private fun handsTheCancelOn(code: String, blockEnd: Int): Boolean {
        val handler = Regex("""^\s*\.(onFailure|getOrElse)\s*\{""").find(code.substring(minOf(blockEnd + 1, code.length))) ?: return false
        val open = blockEnd + 1 + handler.range.last
        var depth = 0
        var end = open
        while (end < code.length) {
            when (code[end]) { '{' -> depth++; '}' -> if (--depth == 0) break }
            end++
        }
        return Regex("""is (kotlinx\.coroutines\.)?CancellationException\)\s*throw\b""").containsMatchIn(code.substring(open, minOf(end, code.length)))
    }

    private fun withoutOwnCoroutines(block: String): String {
        var text = block
        while (true) {
            val open = ownCoroutine.find(text, 1) ?: return text
            val start = open.range.last
            var depth = 0
            var end = start
            while (end < text.length) {
                when (text[end]) { '{' -> depth++; '}' -> if (--depth == 0) break }
                end++
            }
            text = text.substring(0, open.range.first) + text.substring(minOf(end + 1, text.length))
        }
    }

    /**
     * The other way round: `runSuspendCatchingPreservingCancellation` and `resultCatching` hand every cancel on, also
     * one that is not the caller's. Awaiting another job's Deferred inside them throws that job's cancel when it was
     * cancelled, and the caller ends as if it had been cancelled itself, losing its own failure (a failed ZIP save that
     * awaited the downloads it had cancelled, for their clean-up, ended as cancelled). A Deferred is awaited with
     * `awaitResult()`, which hands on only the caller's own cancel.
     */
    @Test fun anotherJobsCancelIsNeverTakenForTheCallers() {
        val found = files.flatMap { file -> deferredAwaits(file.nameWithExtension, file.text) }
        assertEquals("await a Deferred with awaitResult() (its cancel is not the caller's)", emptyList<String>(), found)
    }

    @Test fun theAwaitRuleFindsTheEarlierZipCleanUp() {
        val earlier = """
            suspend fun clean(launched: List<Deferred<Item>>) {
                launched.forEach { deferred ->
                    val ready = runSuspendCatchingPreservingCancellation { deferred.await() }.getOrNull()
                }
                val shown = runSuspendCatchingPreservingCancellation { summarizer.checkFeatureStatus().await() }
                val fixed = deferred.awaitResult().getOrNull()
            }
        """.trimIndent()
        assertEquals(listOf("Sample.kt:3"), deferredAwaits("Sample.kt", earlier))
    }

    private fun deferredAwaits(name: String, text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        return Regex("""(?<![\w.])(?:runSuspendCatchingPreservingCancellation|resultCatching)\s*(?:<[^>]*>)?\s*\{""").findAll(code).flatMap { open ->
            val start = open.range.last
            var depth = 0
            var end = start
            while (end < code.length) {
                when (code[end]) { '{' -> depth++; '}' -> if (--depth == 0) break }
                end++
            }
            val block = withoutOwnCoroutines(code.substring(start, minOf(end + 1, code.length)))
            // A value held in a name and awaited: a Deferred. A call's answer awaited (a Play services Task, a future) is not.
            Regex("""(?<![\w.])\w+\.await\(\)""").findAll(block).map {
                "$name:${code.substring(0, start + it.range.first).count { c -> c == '\n' } + 1}"
            }
        }.distinct().toList()
    }

    private fun findings(name: String, text: String, suspending: Set<String>, members: Set<String> = emptySet()): List<String> {
        val code = blankCommentsAndStrings(text)
        val types = typesOf(text, code)
        return Regex("""(?<![\w.])runCatching\s*\{""").findAll(code).mapNotNull { open ->
            val start = open.range.last
            var depth = 0
            var end = start
            while (end < code.length) {
                when (code[end]) { '{' -> depth++; '}' -> if (--depth == 0) break }
                end++
            }
            if (handsTheCancelOn(code, end)) return@mapNotNull null
            val block = withoutOwnCoroutines(code.substring(start, minOf(end + 1, code.length)))
            // Play services' Tasks.await blocks a thread; it is not the coroutine await.
            val calls = Regex("""(?<![\w])(\w+)\s*(?:\(|\{)""").findAll(block.replace(Regex("""\bTasks\.await\b"""), "Tasks.blockingAwait"))
                .map { it.groupValues[1] }
            val typed = Regex("""(?<![\w.])(\w+)\??\.(\w+)\s*\(""").findAll(block)
                .any { m -> types[m.groupValues[1]].orEmpty().any { "$it.${m.groupValues[2]}" in members } }
            if (typed || calls.any { it in suspending }) "$name:${code.substring(0, open.range.first).count { it == '\n' } + 1}" else null
        }.toList()
    }
}
