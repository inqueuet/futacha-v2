package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a mode's screen shows changes in the order the person moved, never after a later move (ScreenMoves).
 *
 * - Each listed screen state of a mode is made with `movedBy` (or `rememberMovedBy`): every write of it is a move, after
 *   which an open still loading shows nothing.
 * - No listed screen state is written, and no listed move is made, in a block that runs later (a launch, an effect, a
 *   collection, a completion handler): it lands whenever its wait ends, over whatever the person went to since. A
 *   change that has to load first is asked for with `ScreenMoves.open`; one whose work must run to its end takes a
 *   ticket (`ask`, or `sinceNow` when the app decides) and moves in `showIfLatest(ticket) { }`.
 *
 * Found by this rule when it was made (2026-12-21): futaber's saved threads and MHT files, opened in a launch that set
 * the copy shown offline when the file was read, over a board or a thread opened since (only a second open of the same
 * kind stopped the first).
 */
class ScreenMovesArchitectureTest {
    /**
     * A mode's screen: the [states] that hold what it shows, or (toshiaki's workspace, changed by a reducer) the [moves]
     * that change what it shows, as calls.
     */
    private class Mode(val folder: String, val states: Set<String>, val moves: Regex? = null, val topLevelPrefix: String? = null)

    @Test fun everyScreenStateIsAMove() {
        val declarations = MODES.associateWith { mode ->
            filesOf(mode).flatMap { file ->
                val code = blankCommentsAndStrings(file.text)
                mode.states.flatMap { name ->
                    Regex("""\b(?:var|val)\s+${name}(?:State)?\s*(?:by|=)""").findAll(code)
                        .map { Triple(file.name, lineOf(code, it.range.first), name) to statementAt(code, it.range.first) }.toList()
                }
            }
        }
        val moving = Regex("""\b(?:rememberMovedBy|movedBy)\(""")
        val missing = MODES.flatMap { mode ->
            mode.states.filter { name -> declarations.getValue(mode).none { (at, text) -> at.third == name && moving.containsMatchIn(text) } }
                .map { "${mode.folder}$it" }
        }
        assertEquals("a listed screen state is not made with movedBy (or its name changed: update the table)", emptyList<String>(), missing)
        val bypasses = declarations.values.flatten()
            .filter { (_, text) -> Regex("""\bmutableStateOf\b""").containsMatchIn(text) && !moving.containsMatchIn(text) }
            .map { (at, _) -> "${at.first}:${at.second}:${at.third}" }
        assertEquals("a screen state made without movedBy", emptyList<String>(), bypasses)
    }

    /** The statement starting at [start]: to the end of the line where its brackets close, and on over `.` chains. */
    private fun statementAt(code: String, start: Int): String {
        var depth = 0
        var at = start
        while (at < code.length) {
            when (code[at]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> depth--
                '\n' -> if (depth <= 0 && !code.substring(at + 1).trimStart().startsWith(".")) return code.substring(start, at)
            }
            at++
        }
        return code.substring(start)
    }

    @Test fun noScreenStateIsWrittenInABlockThatRunsLater() {
        val found = MODES.flatMap { mode -> filesOf(mode).flatMap { lateWrites(it.name, blankCommentsAndStrings(it.text), mode.states, mode.moves) } }
        val counted = found.groupingBy { it.substringBeforeLast(':').substringBeforeLast(':') + ":" + it.substringAfterLast(':') }.eachCount()
        assertEquals(
            "a screen state written, or a move made, in a block that runs later lands over a later move: open it with " +
                "ScreenMoves.open, or move in showIfLatest. Found at: $found",
            KNOWN, counted.toSortedMap(),
        )
    }

    /**
     * futacha's AI commands move the screen through the router's `updateNavigationState`, after waits (the unlock, the
     * lists, a post being sent, a store write): every run hands the router one that moves only while its ticket is the
     * newest, and answers when it did not (`aiMover`, which reads `showIfLatest`'s answer: it was dropped, and a refused
     * move was told as done).
     */
    @Test fun everyAiCommandMovesOnlyWhileItsTicketIsTheNewest() {
        val runs = ProductionCode.files.filter { it.extension == "kt" }.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            Regex("""(?<![\w.])(?<!fun )executeFutachaAiCommand\s*\(""").findAll(code).map { m ->
                val open = code.indexOf('(', m.range.first)
                "${file.name}:${lineOf(code, m.range.first)}" to code.substring(open, close(code, open, '(', ')') + 1)
            }.toList()
        }
        assertTrue("no AI command run found", runs.isNotEmpty())
        val unticketed = runs.filterNot { (_, call) -> "aiMover(" in call }.map { it.first }
        assertEquals("an AI command run whose screen moves are not on a ticket", emptyList<String>(), unticketed)
    }

    /**
     * toshiaki's screen is one state changed through its reducer, not a state written in place: its dispatch is where a
     * move happens (another host or tab shown), so a ticket taken before it is dropped after it.
     */
    @Test fun toshiakiDispatchIsAMoveWhenItShowsAnotherHostOrTab() {
        val file = ProductionCode.files.single { it.name == "ToshiakiAppActions" && it.extension == "kt" }
        val code = blankCommentsAndStrings(file.text)
        val start = Regex("""\bfun\s+dispatchToshiakiEvent\b""").find(code)?.range?.first
            ?: error("dispatchToshiakiEvent is gone: update this rule")
        val body = code.substring(code.indexOf('{', start), close(code, code.indexOf('{', start), '{', '}') + 1)
        assertTrue(
            "toshiaki's dispatch no longer counts a change of host or tab as a move",
            Regex("""reduction\.state\.host\s*!=\s*state\.host\s*\|\|\s*reduction\.state\.activeTabKey\s*!=\s*state\.activeTabKey\s*\)\s*appNavigation\.moves\.moved\(\)""")
                .containsMatchIn(body),
        )
    }

    @Test fun theRuleFindsTheEarlierOpens() {
        val earlier = """
            fun openSaved(scope: CoroutineScope) = { saved ->
                appSaved.openSavedJob = scope.launch {
                    val page = withContext(parsing) { load(saved) }
                    offlineView = FutaberOfflineView(page)
                    managePanelOpen = false
                }
            }
            fun openMix() = launchStore("open mix") { val id = make(); if (id != null) { openThread = null; mixId = id } }
            fun later(job: Job) = job.invokeOnCompletion { offlineView = null }
            fun mix(move: ScreenMove) = launchStore("open mix") { val id = make(); moves.showIfLatest(move) { mixId = id } }
        """.trimIndent()
        assertEquals(
            listOf("X:4:offlineView", "X:5:managePanelOpen", "X:8:openThread", "X:8:mixId", "X:9:offlineView"),
            lateWrites("X", blankCommentsAndStrings(earlier), MODES.first().states),
        )
        val now = """
            fun openSaved(scope: CoroutineScope) = { saved ->
                appSaved.moves.open(scope, load = { load(saved) }, failed = { savedNotice = it.message }) { page ->
                    offlineView = FutaberOfflineView(page)
                    managePanelOpen = offlineView == null
                }
            }
            fun close() = scope.launch { val offlineView = 1; drawer.close() }
        """.trimIndent()
        assertEquals(emptyList<String>(), lateWrites("X", blankCommentsAndStrings(now), MODES.first().states))
        val toshiaki = MODES.first { it.folder == "/ui/toshiaki/" }
        val earlierMht = """
            fun openMht(opened: Opened) {
                scope.launch {
                    val board = store.upsertBoard(opened.board)
                    dispatch(ClassicEvent.OpenThread(tab.key, ClassicThreadOrigin.MAIN))
                    dispatch(ClassicEvent.PushOverlay(menu))
                    moves.showIfLatest(move) { dispatch(ClassicEvent.OpenThread(tab.key, ClassicThreadOrigin.MAIN)) }
                }
            }
        """.trimIndent()
        assertEquals(listOf("X:4:OpenThread"), lateWrites("X", blankCommentsAndStrings(earlierMht), toshiaki.states, toshiaki.moves))
    }

    /**
     * What is selected in the store is what the screen follows: a slow open (a saved thread, an MHT file, a link) that
     * selected its tab there took the thread the person had gone to since off the screen, though its own move was
     * dropped. So every production write of an opened tab says whether it is selected, and としあき(仮)'s, which all come
     * after a wait, never say a plain yes.
     */
    @Test fun everyOpenedTabSaysWhetherItIsSelected() {
        val calls = ProductionCode.files.filter { it.extension == "kt" }.flatMap { openTabCalls(it.nameWithExtension, it.path, it.text) }
        assertTrue("found only ${calls.size} opened tabs", calls.size >= 8)
        assertEquals("tabs opened with no word on whether they are selected", emptyList<String>(), calls.filter { it.second != null }.map { "${it.first}: ${it.second}" })
        assertEquals(
            listOf("no select", "selected whatever was moved to since", null, null),
            openTabCalls("X", "/ui/toshiaki/X.kt", """
                store.openTab(tab, entry)
                store.openTab(tab, entry, select = true)
                store.openTab(tab, entry, select = moves.isLatest(move))
                fun later() = other.openTab(tab(a, b), entry, select = chosen())
            """).map { it.second },
        )
    }

    private fun openTabCalls(name: String, path: String, source: String): List<Pair<String, String?>> {
        val code = blankCommentsAndStrings(source)
        return Regex("""\.openTab\(""").findAll(code).map { call ->
            val arguments = code.substring(call.range.last, close(code, call.range.last, '(', ')') + 1)
            val select = Regex("""\bselect\s*=\s*([\w.]+)""").find(arguments)?.groupValues?.get(1)
            "$name:${lineOf(code, call.range.first)}" to when {
                select == null -> "no select"
                select == "true" && "/ui/toshiaki/" in path.replace('\\', '/') -> "selected whatever was moved to since"
                else -> null
            }
        }.toList()
    }

    /**
     * The end of an open (shown, failed, or overtaken by a later move) is handed to its caller, which names it: a caller
     * that took any end for "shown" ran an AI command on another thread than the one asked for.
     */
    @Test fun everyCallerOfAnOpenReadsHowItEnded() {
        val unread = Regex("""(?<!fun )\bopenCanonicalThread\((?:[^(){}]|\([^(){}]*\))*\)\s*\{(?!\s*\w+\s*->)""")
        val callers = ProductionCode.files.filter { "/ui/toshiaki/" in it.path.replace('\\', '/') }.map { it.nameWithExtension to blankCommentsAndStrings(it.text) }
        assertTrue(callers.count { "openCanonicalThread(" in it.second } >= 4)
        assertEquals(emptyList<String>(), callers.filter { (_, code) -> unread.containsMatchIn(code) }.map { it.first })
        assertTrue(unread.containsMatchIn("openCanonicalThread(parsed, board) { onConsumed(raw) }"))
        assertTrue(!unread.containsMatchIn("openCanonicalThread(parsed, board) { end -> when (end) { } }"))
    }

    @Test fun everyModeFolderAndKnownPlaceExists() {
        MODES.forEach { mode -> assertTrue("no files under ${mode.folder}", filesOf(mode).isNotEmpty()) }
        val names = ProductionCode.files.map { it.name }.toSet()
        KNOWN.keys.forEach { place -> assertTrue("$place names no file", place.substringBefore(':') in names) }
    }

    /** The mode's files: under its folder, or (futacha, whose screen files sit in `ui` itself) named with its prefix there. */
    private fun filesOf(mode: Mode) = ProductionCode.files.filter { file ->
        val path = file.path.replace('\\', '/')
        file.extension == "kt" && when (val prefix = mode.topLevelPrefix) {
            null -> mode.folder in path
            else -> path.substringBeforeLast('/').endsWith(mode.folder.trimEnd('/')) && file.name.startsWith(prefix)
        }
    }

    /** The writes of [states] inside a block that runs later, as "file:line:state". */
    private fun lateWrites(file: String, code: String, states: Set<String>, moves: Regex? = null): List<String> {
        val assigned = Regex("""(?<![\w.])(${states.joinToString("|")})\s*=(?!=)""").takeIf { states.isNotEmpty() }
        val written = listOfNotNull(assigned, moves)
        fun blocksOf(calls: Regex) = calls.findAll(code).mapNotNull { m ->
            var at = m.range.last + 1
            while (at < code.length && code[at].isWhitespace()) at++
            if (at < code.length && code[at] == '(') at = close(code, at, '(', ')') + 1
            while (at < code.length && code[at].isWhitespace()) at++
            if (at < code.length && code[at] == '{') at..close(code, at, '{', '}') else null
        }.toList()
        val blocks = blocksOf(LATER)
        // A move in `showIfLatest(ticket) { }` runs only while no later move was made.
        val checked = blocksOf(Regex("""(?<!\w)showIfLatest\s*(?=\()"""))
        return written.asSequence().flatMap { it.findAll(code) }.sortedBy { it.range.first }
            .filter { w -> blocks.any { w.range.first in it } && checked.none { w.range.first in it } }
            // A local of the same name declared in the block is not the screen's state, nor is a named argument.
            .filterNot { w -> Regex("""\b(?:val|var)\s*$""").containsMatchIn(code.substring(maxOf(0, w.range.first - 8), w.range.first)) }
            .filterNot { w -> code.substring(0, w.range.first).trimEnd().lastOrNull() in setOf('(', ',') }
            .map { "$file:${lineOf(code, it.range.first)}:${it.groupValues[1]}" }
            .distinct().toList()
    }

    private fun lineOf(code: String, at: Int) = code.substring(0, at).count { it == '\n' } + 1

    private fun close(code: String, open: Int, opening: Char, closing: Char): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) { opening -> depth++; closing -> if (--depth == 0) return i }
        }
        return code.length - 1
    }

    private companion object {
        /** Calls whose block runs later than the line that makes them. */
        val LATER = Regex(
            """(?<!\w)(?:launch|async|launchAlwaysCleaning|launchStore|launchStoreSafely|launchTold|LaunchedEffect|DisposableEffect|""" +
                """invokeOnCompletion|collect|collectLatest|onEach|produceState|restore)(?=\s*[({])""",
        )

        val MODES = listOf(
            Mode("/ui/futaber/", setOf("selectedBoardId", "openThread", "offlineView", "mixId", "managePanelOpen", "settingsOpen")),
            Mode("/ui/ftutter/", setOf("screen"), Regex("""(?<![\w.])(?<!fun )(openThread|openCatalog|openTabUrl|openThreadUrl|openThreadLink|openBoardLink)\s*\(""")),
            Mode("/ui/", setOf("navigationState"), Regex("""(?<![\w])(updateNavigationState)\s*\("""), topLevelPrefix = "Futacha"),
            // The events that change which screen, board or thread the workspace shows.
            Mode(
                "/ui/toshiaki/", emptySet(),
                Regex("""(?<![\w.])(?:dispatch|latestDispatch|dispatchFn)\s*\(\s*(?:requested\s*=\s*)?ClassicEvent\.(OpenCatalog|OpenThread|SelectTab|OpenHost|Back|CloseTab|CloseTabs)\b"""),
            ),
        )

        /** Places kept ("file:state or event" to how many), each with its reason. */
        val KNOWN = sortedMapOf(
            // The mix is turned off: the screen leaves it at once, whatever was moved to (an effect with no wait first).
            "FutaberApp:mixId" to 1,
            // An AI command deleted a board: its catalog, if it is still the host when the deletion is stored, goes to
            // the board list. It follows the screen as it is then, so it cannot cover a later move.
            "ToshiakiAppAiCommands:OpenHost" to 1,
            // A host whose board or tab is gone leaves at once (the catalog, thread, post, post-build, gallery and
            // viewer hosts, and the saved threads without their store). The effect runs only while that host is
            // shown and does not wait first, so it cannot land after a move.
            "ToshiakiAppHosts:Back" to 5,
            "ToshiakiAppHosts:OpenHost" to 2,
            // ftutter: a catalog or thread screen whose board is gone goes to the board list at once; in two panes, a
            // catalog opens its last thread beside it at once when it appears, and only while it is still the screen.
            "FtutterAppFrame:screen" to 1,
            "FtutterAppFrame:openThread" to 1,
            // futacha: a thread selection is cleared at once when no board is selected, and a mix selection that no
            // longer exists is put right at once (effects with no wait first, on the state as it is then).
            "FutachaApp:navigationState" to 2,
        )
    }
}
