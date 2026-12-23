package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A one-shot read of the stored settings (`stateStore.x.first()`, a `combine` of them) fails with the read's error once
 * its retries are spent. Where a screen starts the work (`produceState`, `LaunchedEffect`, a `launch`), nothing above
 * takes that failure, and the app ends: the start's theme and the sharing of the save location did. So such a read is
 * caught between it and the block that starts the work (`runSuspendCatchingPreservingCancellation`, `resultCatching`,
 * a `try` with a `catch`), and says what happens instead. A read in a plain suspend function is its caller's to catch.
 */
class EffectReadFailureArchitectureTest {
    @Test fun aStoredReadInAScreensWorkIsCaught() {
        val reads = ProductionCode.files.sumOf { READ.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("the stored reads were found: $reads", reads >= 20)
        val found = ProductionCode.files.flatMap { file -> uncaught(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("stored reads in a screen's work with no catch", emptyList<String>(), found)
    }

    /**
     * The settings' flows are known by their names (whatever the store is called, `?.` included), and a suspend function
     * that reads one without a catch hands the failure to its caller, in whatever file: the work that starts it catches.
     * Only a name declared once in the app is followed (`load` and `write` are the names of a dozen functions).
     */
    @Test fun aSettingReadThroughAnyNameAndFunctionIsCaught() {
        val flows = Regex("""(?m)^    val (\w+): (?:State)?Flow<""").findAll(ProductionCode.files.single { it.nameWithExtension == "AppStateStore.kt" }.text)
            .map { it.groupValues[1] }.toSet()
        assertTrue("the settings' flows were found: ${flows.size}", flows.size >= 40)
        val sources = ProductionCode.files.byName { it }
        assertEquals("settings read in a screen's work with no catch", emptyList<String>(), uncaughtSettings(sources, flows))
    }

    @Test fun theSettingsRuleFindsTheEarlierCode() {
        val earlier = mapOf(
            "Reply.kt" to """
                fun submit() { coroutineScope.launch { if (!noticeSeen(deps.stateStore)) return@launch } }
                suspend fun noticeSeen(stateStore: AppStateStore?): Boolean { return !mayAsk(stateStore) }
            """,
            "Notice.kt" to "suspend fun mayAsk(stateStore: AppStateStore?): Boolean { val store = stateStore ?: return false\n return !store.hasShown.first() }",
            "Catalog.kt" to "LaunchedEffect(command) { val key = stateStore?.lastKey?.first() ?: shown }",
        )
        val flows = setOf("hasShown", "lastKey")
        assertEquals(listOf("Catalog.kt: lastKey", "Reply.kt: noticeSeen"), uncaughtSettings(earlier, flows))
        val later = earlier + ("Notice.kt" to "suspend fun mayAsk(s: AppStateStore): Boolean { return runSuspendCatchingPreservingCancellation { !s.hasShown.first() }.getOrDefault(false) }") +
            ("Catalog.kt" to "LaunchedEffect(command) { val key = try { stateStore?.lastKey?.first() } catch (failure: Exception) { null } }")
        assertEquals(emptyList<String>(), uncaughtSettings(later, flows))
    }

    /** The same for the shared store's calls, also through a local function (`suspend fun show() { store.load… }`) a screen starts. */
    @Test fun aCallOfTheSharedStoreInAScreensWorkIsCaught() {
        val calls = Regex("""suspend fun (?:<[^>]*> )?(\w+)\(""")
            .findAll(ProductionCode.files.single { it.nameWithExtension == "ClassicStore.kt" }.text).map { it.groupValues[1] }.toSet()
        assertTrue("the store's calls were found: ${calls.size}", calls.size >= 50)
        val catching = ProductionCode.files.flatMap { functionsThatCatch(blankCommentsAndStrings(it.text)) }.toSet() + "launchThreadStoreSafely"
        // It hands its block to the snackbar's launchStore or launchTold, which catch: seen here, since it has no body of its own.
        assertTrue("launchThreadStoreSafely is still there", ProductionCode.files.any { "fun launchThreadStoreSafely(" in it.text })
        val found = ProductionCode.files.flatMap { file -> uncaughtStoreCalls(file.text, calls, catching).map { "${file.nameWithExtension}: $it" } }
        assertEquals("the shared store's calls in a screen's work with no catch", emptyList<String>(), found)
    }

    @Test fun theStoreRuleFindsTheEarlierCode() {
        val earlier = """
            val status by produceState<Status?>(null, tab.key) { value = statusOf(tab, store.loadDropped(tab.boardKey)) }
            suspend fun showPrevious() { val snapshot = store.loadSnapshot(board.key) }
            val undo = { scope.launch { showPrevious() } }
            launchSafely("undo") { showPrevious() }
            LaunchedEffect(tab) { try { store.loadDropped(key) } catch (failure: Exception) { tell(failure) } }
        """.trimIndent()
        assertEquals(listOf("store.loadDropped", "store.loadSnapshot through showPrevious"),
            uncaughtStoreCalls(earlier, setOf("loadDropped", "loadSnapshot"), setOf("launchSafely")))
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val startupTheme by produceState<FutachaStartupTheme?>(initialValue = null, key1 = stateStore) {
                value = combine(stateStore.themeMode, stateStore.themePalette) { mode, palette -> FutachaStartupTheme(mode, palette) }.first()
            }
            LaunchedEffect(store) {
                store.isLoaded.first { it }
                val startLocation = appStateStore.manualSaveLocation.first()
            }
        """.trimIndent()
        assertEquals(listOf("combine(stateStore.", "appStateStore.manualSaveLocation.first()"), uncaught(earlier))
        val later = """
            val startupTheme by produceState<FutachaStartupTheme?>(initialValue = null, key1 = stateStore) {
                value = runSuspendCatchingPreservingCancellation { combine(stateStore.themeMode, stateStore.themePalette) { m, p -> T(m, p) }.first() }
                    .getOrElse { T.Default }
            }
            LaunchedEffect(store) {
                try { val boards = stateStore.boards.first() } catch (failure: Exception) { show(failure) }
            }
            suspend fun plain() = stateStore.boards.first()
            suspend fun pass(operation: String, update: suspend () -> Unit) { runSuspendCatchingPreservingCancellation { update() }.onFailure { tell(it) } }
            launch { flow.collect { pass("history") { val boards = stateStore.boards.first() } } }
            val update: suspend () -> Unit = { stateStore.boards.first() }
        """.trimIndent()
        assertEquals(emptyList<String>(), uncaught(later))
    }

    private companion object {
        val READ = Regex("""\b(?:stateStore|appStateStore)\.[a-zA-Z]+(?:\([^()]*\))?\.first\(\)|\bcombine\(\s*(?:\w+\.)?(?:stateStore|appStateStore)\.""")
        private val ROOT = Regex("""\b(?:produceState|LaunchedEffect|launch)\b\s*(?:<[^>]*>)?\s*(?:\([^{}]*\))?\s*$""")
        /** Queues that take any failure of the work handed to them (each logs it and goes on): `Name.function`. */
        private val QUEUES = Regex("""\b(?:FutachaDraftWriter\s*\.\s*enqueue|FutaberPasteboardFiles\s*\.\s*shared\s*\.\s*runToTheEnd)\s*(?:\([^()]*\))?\s*$""")
        private val CATCHING = Regex("""(?:Catching\w*|resultCatching)\s*(?:\([^()]*\))?\s*$""")

        /** The functions of [code] whose own body catches: a block handed to one of them is caught. */
        fun functionsThatCatch(code: String): List<String> = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?]+\.)?(\w+)\s*\([^{}]*\{""").findAll(code)
            .filter { Regex("""Catching\w*\s*(?:\([^()]*\))?\s*\{|\bcatch\s*\(""").containsMatchIn(blockAt(code, it.range.last)) }
            .map { it.groupValues[1] }.toList()

        private fun blockAt(code: String, open: Int): String {
            var depth = 0
            var end = open
            while (end < code.length) {
                when (code[end]) { '{' -> depth++; '}' -> depth-- }
                if (depth == 0) break
                end++
            }
            return code.substring(open, end)
        }

        fun uncaughtStoreCalls(source: String, calls: Set<String>, catching: Set<String>): List<String> {
            val code = blankCommentsAndStrings(source)
            val found = mutableListOf<String>()
            val seen = mutableSetOf<String>()
            val open = ArrayDeque(Regex("""\b(?:\w+\.)?[sS]tore\.(\w+)\(""").findAll(code).filter { it.groupValues[1] in calls }
                .map { it.range.first to it.value.removeSuffix("(") }.toList())
            while (open.isNotEmpty()) {
                val (at, label) = open.removeFirst()
                when (val end = endOfTheWay(code, at, catching)) {
                    "a root" -> found += label
                    null -> Unit
                    else -> if (seen.add(end)) Regex("""(?<!fun )\b$end\(""").findAll(code).forEach { open += it.range.first to "${label.substringBefore(" through")} through $end" }
                }
            }
            return found.sorted()
        }

        /** Where the failure of the call at [at] goes: "a root" that nothing is above, the local function to follow, or null (caught, or the caller's). */
        private fun endOfTheWay(code: String, at: Int, catching: Set<String>): String? {
            var depth = 0
            var index = at
            while (index > 0) {
                index--
                when (code[index]) {
                    '}' -> depth++
                    '{' -> if (depth > 0) depth-- else {
                        val head = code.substring((index - 300).coerceAtLeast(0), index).trimEnd()
                        val called = Regex("""(\w+)\s*(?:\([^{}]*?\))?\s*$""").find(head)?.groupValues?.get(1)
                        val told = Regex("""(\w+)\s*\([^()]*\)\s*$|(\w+)\s*$""").find(head)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                        if (CATCHING.containsMatchIn(head) || QUEUES.containsMatchIn(head) || (called in catching || told in catching) && !ROOT.containsMatchIn(head)) return null
                        if (head.endsWith("try") && caughtAfter(code, index)) return null
                        if (ROOT.containsMatchIn(head)) return "a root"
                        Regex("""\bfun\s+(?:[\w.<>?]+\.)?(\w+)[^{}]*$""").find(head)?.let { return it.groupValues[1] }
                    }
                }
            }
            return null
        }

        fun uncaught(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return READ.findAll(code).filter { inUncaughtRoot(code, it.range.first) }.map { it.value }.toList()
        }

        fun uncaughtSettings(sources: Map<String, String>, flows: Set<String>): List<String> {
            val codes = sources.mapValues { blankCommentsAndStrings(it.value) }
            val found = sortedSetOf<String>()
            val declared = codes.values.flatMap { code -> Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?]+\.)?(\w+)\s*\(""").findAll(code).map { it.groupValues[1] } }
                .groupingBy { it }.eachCount()
            val passedOn = mutableSetOf<String>()
            var asked = Regex("""\.(${flows.joinToString("|")})\??(?:\.\w+\([^()]*\))?\??\.first\(\)""")
            while (true) {
                val next = mutableSetOf<String>()
                for ((file, code) in codes) for (read in asked.findAll(code)) {
                    when (val end = endOfRead(code, read.range.first)) {
                        "" -> found += "$file: ${read.groupValues[1]}"
                        null -> Unit
                        else -> if (declared[end] == 1 && passedOn.add(end)) next += end
                    }
                }
                if (next.isEmpty()) return found.toList()
                asked = Regex("""(?<!fun )(?<![\w.])(${next.joinToString("|")})\(""")
            }
        }

        /** Where the failure of the read at [at] goes: "" a screen's work, the suspend function it leaves by, null caught. */
        private fun endOfRead(code: String, at: Int): String? {
            var depth = 0
            var index = at
            while (index > 0) {
                index--
                when (code[index]) {
                    '}' -> depth++
                    '{' -> if (depth > 0) depth-- else {
                        val head = code.substring((index - 400).coerceAtLeast(0), index).trimEnd()
                        if (CATCHING.containsMatchIn(head) || QUEUES.containsMatchIn(head) || handedToACatch(code, head)) return null
                        if (head.endsWith("try") && caughtAfter(code, index)) return null
                        if (ROOT.containsMatchIn(head)) return ""
                        val function = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?]+\.)?(\w+)\s*\((?:(?!\bfun\b)[^{}])*$""").find(head)
                        if (function != null) return function.groupValues[1].takeIf { Regex("""\bsuspend\s[^\n]*$""").containsMatchIn(head.substring(0, function.range.first)) }
                    }
                }
            }
            return null
        }

        /** Whether the read at [at] is in a block that starts a screen's work, with no catch between them. */
        private fun inUncaughtRoot(code: String, at: Int): Boolean {
            var depth = 0
            var index = at
            while (index > 0) {
                index--
                when (code[index]) {
                    '}' -> depth++
                    '{' -> if (depth > 0) depth-- else {
                        val head = code.substring((index - 200).coerceAtLeast(0), index).trimEnd()
                        if (CATCHING.containsMatchIn(head) || handedToACatch(code, head)) return false
                        if (head.endsWith("try") && caughtAfter(code, index)) return false
                        if (ROOT.containsMatchIn(head)) return true
                        if (Regex("""\bfun\b[^{}]*$""").containsMatchIn(head)) return false
                    }
                }
            }
            return false
        }

        /** Whether the block after [head] is handed to a function of the same file whose body catches (`pass(…) { }`). */
        private fun handedToACatch(code: String, head: String): Boolean {
            val name = Regex("""(\w+)\s*(?:\([^()]*\))?\s*$""").find(head)?.groupValues?.get(1) ?: return false
            val declared = Regex("""\bfun\s+$name\s*\(""").find(code) ?: return false
            val open = code.indexOf('{', declared.range.last).takeIf { it >= 0 } ?: return false
            var depth = 0
            var end = open
            while (end < code.length) {
                when (code[end]) { '{' -> depth++; '}' -> depth-- }
                if (depth == 0) break
                end++
            }
            val body = code.substring(open, end)
            return Regex("""Catching\w*\s*(?:\([^()]*\))?\s*\{|\bcatch\s*\(""").containsMatchIn(body)
        }

        /** Whether the `try` block opening at [brace] is followed by a `catch`. */
        private fun caughtAfter(code: String, brace: Int): Boolean {
            var depth = 0
            var at = brace
            while (at < code.length) {
                when (code[at]) { '{' -> depth++; '}' -> depth-- }
                if (depth == 0) break
                at++
            }
            return code.substring((at + 1).coerceAtMost(code.length)).trimStart().startsWith("catch")
        }
    }
}
