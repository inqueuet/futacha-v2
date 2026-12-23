package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What an Activity result is for lives in saved state, not in a plain `remember`: a screen made again while the other
 * app shows (a rotation, the process ended in the background) gets the result, and its `remember` starts empty. Before
 * 2026-12-15 the video picker, the model import, the custom font and the futaber wallpaper kept what they picked for in
 * `remember` only, and dropped the result (or gave it to nothing) after a remaking.
 *
 * The rule: no state held by a plain `remember` (a state, an array, a collection, an atomic) is taken whole into a
 * local in a result callback (`val request = pending`, `val change = asked[0] ?: return`), the shape of a slot set at
 * the launch for its result. The callbacks are those of a launcher, of a function that wraps one (found from the code:
 * a `remember...` factory whose body registers a launcher or calls such a factory), and the lambdas passed to such a
 * factory. Reading the screen's current state (a busy flag, the text being written) is right in a callback, which runs
 * in the newest composition. What a launch is for goes in its purpose (`rememberPurposeResultLauncher`) or in
 * `rememberSaveable`.
 */
class ResultWaitArchitectureTest {
    private val registration = Regex("""\b(rememberExperienceProfileActivityResultLauncher|rememberPurposeResultLauncher)\s*\(""")
    private val rememberedState = Regex(
        """\b(?:var|val)\s+(\w+)\s*(?::[^=]+?)?(?:by|=)\s*(?:androidx\.compose\.runtime\.)?remember\s*(?:\([^)]*\))?\s*\{\s*""" +
            """(?:androidx\.compose\.runtime\.)?(?:mutableStateOf|mutableIntStateOf|mutableLongStateOf|mutableStateListOf|""" +
            """mutableStateMapOf|arrayOfNulls|arrayOf|mutableListOf|mutableSetOf|mutableMapOf|""" +
            """(?:java\.util\.concurrent\.atomic\.)?Atomic\w+)\b"""
    )
    /** A holder object kept in a plain `remember` (`val dialogs = remember(path) { DialogState() }`). */
    private val rememberedHolder = Regex(
        """\bval\s+(\w+)\s*=\s*(?:androidx\.compose\.runtime\.)?remember\s*(?:\([^)]*\))?\s*\{\s*[A-Z]\w*\s*\("""
    )

    /**
     * A local delegated to a state field of such a holder (`var kind by dialogs.kindState`): the field lives as long as
     * the holder's `remember`, and is as empty after a remaking. The toshiaki backup pickers kept what they were opened
     * for there, and a remade screen restored settings from the folder chosen for a save.
     */
    private fun holderState(text: String): Set<String> {
        val holders = rememberedHolder.findAll(text).map { it.groupValues[1] }.toSet()
        if (holders.isEmpty()) return emptySet()
        val delegated = Regex("""\b(?:var|val)\s+(\w+)\s*(?::[^=]+?)?by\s+(?:${holders.joinToString("|")})\.\w+""")
        return delegated.findAll(text).map { it.groupValues[1] }.toSet()
    }

    /**
     * A top-level function: a launcher belongs to the function around it, not to a local helper declared before it inside
     * (a local `fun` once hid the folder picker, and the reads of its callers were no longer looked at).
     */
    private val declaration = Regex("""(?m)^(?:(?:internal|private|public|inline|suspend)\s+)*fun\s+(?:<[^>]*>\s*)?(\w+)\s*\(""")

    /** A wrapper is a `remember...` factory (a screen that only uses a launcher somewhere inside is not one). */
    private fun isFactory(name: String) = name.startsWith("remember")

    /** The one read allowed, with its reason. */
    private val allowed = mapOf(
        "FutaberViewerPlatform.kt:pendingDone" to "a function cannot be saved; a screen made again tells onRestoredDone",
    )

    private data class Source(val name: String, val text: String)

    private val sources by lazy { ProductionCode.files.map { Source(it.nameWithExtension, blankCommentsAndStrings(it.text)) } }

    /** The end (exclusive) of the bracket opened at [open]. */
    private fun closing(text: String, open: Int): Int {
        val pair = mapOf('(' to ')', '{' to '}', '[' to ']')
        val stack = ArrayDeque<Char>()
        for (i in open until text.length) {
            val c = text[i]
            if (c in pair) stack.addLast(pair.getValue(c))
            else if (stack.isNotEmpty() && c == stack.last()) {
                stack.removeLast()
                if (stack.isEmpty()) return i + 1
            }
        }
        return text.length
    }

    /** The arguments and the trailing lambda of the call whose `(` is at [open]. */
    private fun callRegion(text: String, open: Int): IntRange {
        var end = closing(text, open)
        var next = end
        while (next < text.length && text[next].isWhitespace()) next++
        if (next < text.length && text[next] == '{') end = closing(text, next)
        return open until end
    }

    /** The text of the outermost `{ }` blocks in [range]. */
    private fun lambdas(text: String, range: IntRange): String = buildString {
        var i = range.first
        while (i <= range.last) {
            if (text[i] == '{') {
                val end = closing(text, i)
                append(text, i, end).append('\n')
                i = end
            } else i++
        }
    }

    /** The functions that register a launcher or call one that does, to a fixed point. */
    private fun wrappers(): Set<String> {
        val found = mutableSetOf<String>()
        while (true) {
            val calls = Regex("""\b(${(found + setOf("rememberExperienceProfileActivityResultLauncher", "rememberPurposeResultLauncher")).joinToString("|")})\s*\(""")
            val more = sources.flatMap { source ->
                calls.findAll(source.text).mapNotNull { call ->
                    declaration.findAll(source.text.substring(0, call.range.first)).lastOrNull()?.groupValues?.get(1)
                }.filter(::isFactory).toList()
            }.toSet() - found - setOf("rememberExperienceProfileActivityResultLauncher", "rememberPurposeResultLauncher")
            if (more.isEmpty()) return found
            found += more
        }
    }

    /** The reads of plain-`remember` state in result callbacks, as "file:name". */
    private fun reads(source: Source, callees: Regex): List<String> {
        val state = rememberedState.findAll(source.text).map { it.groupValues[1] }.toSet() + holderState(source.text)
        if (state.isEmpty()) return emptyList()
        return callees.findAll(source.text).flatMap { call ->
            val open = source.text.indexOf('(', call.range.first)
            // Only the lambdas handed over (the callbacks): a plain argument (`enabled = !busy`) is read as the call is made.
            val region = lambdas(source.text, callRegion(source.text, open))
            state.filter { name ->
                // Taken whole: to the end of the statement, or through a scope function (`pending.also { pending = null }`,
                // `pending?.let { ... }`, `pending!!`), which the manual save once could have been written as unseen.
                Regex("""\bval\s+\w+\s*(?::[^=\n]+)?=\s*$name\s*(?:\[[^\]]*\]\s*)?(?:\?:|\n|;|\)|!!|\??\.(?:also|let|run|apply|takeIf|takeUnless)\b)""").containsMatchIn(region) ||
                    // Used at once with no local of its own: `pending.also { pending = null }?.invoke(picked)`, `pending?.invoke(picked)`.
                    Regex("""(?<![\w.])$name\s*(?:\[[^\]]*\]\s*)?(?:!!\s*)?\??\.(?:also|let|run|apply|invoke)\b""").containsMatchIn(region)
            }.map { "${source.name}:$it" }
        }.distinct().toList()
    }

    private fun callees(wrappers: Set<String>) =
        Regex("""\b(${(wrappers + setOf("rememberExperienceProfileActivityResultLauncher", "rememberPurposeResultLauncher")).joinToString("|")})\s*\(""")

    @Test
    fun noResultCallbackReadsStateKeptOnlyInRemember() {
        val wrappers = wrappers()
        assertTrue("the wrappers are found: $wrappers", "rememberFutaberPostPhotoPicker" in wrappers)
        assertTrue("a wrapper with a local helper is found: $wrappers", "rememberDirectoryPickerLauncher" in wrappers)
        val callees = callees(wrappers)
        val found = sources.filter { it.name != "ExperienceProfileActivityResultLauncher.kt" }.flatMap { reads(it, callees) }
        assertEquals("plain-remember state read in a result callback", emptyList<String>(), found - allowed.keys)
        assertEquals("allowed reads that are gone", emptySet<String>(), allowed.keys - found.toSet())
        assertTrue("launchers are found", sources.count { registration.containsMatchIn(it.text) } >= 8)
    }

    @Test
    fun theRuleFindsTheEarlierForms() {
        val callees = callees(setOf("rememberPhotoPicker"))
        fun check(text: String) = reads(Source("X.kt", blankCommentsAndStrings(text)), callees)
        // A pending request in remember, read by the callback.
        assertEquals(listOf("X.kt:pending"), check("""
            var pending by remember { mutableStateOf<Request?>(null) }
            val launcher = rememberExperienceProfileActivityResultLauncher(OpenDocument()) { uri, _ ->
                val request = pending
                pending = null
            }
        """))
        // Taken whole through a scope function.
        assertEquals(listOf("X.kt:pending"), check("""
            var pending by remember { mutableStateOf<Request?>(null) }
            val launcher = rememberExperienceProfileActivityResultLauncher(OpenDocument()) { uri, _ ->
                val request = pending.also { pending = null } ?: return@rememberExperienceProfileActivityResultLauncher
            }
        """))
        assertEquals(listOf("X.kt:pending"), check("""
            var pending by remember { mutableStateOf<Request?>(null) }
            val launcher = rememberExperienceProfileActivityResultLauncher(OpenDocument()) { uri, _ ->
                val request = pending?.let { it }
            }
        """))
        // Used at once, with no local of its own.
        for (use in listOf("pending.also { pending = null }?.invoke(uri)", "pending?.invoke(uri)", "pending?.let { it(uri) }", "pending!!.invoke(uri)")) {
            assertEquals(use, listOf("X.kt:pending"), check("""
                var pending by remember { mutableStateOf<((Uri?) -> Unit)?>(null) }
                val launcher = rememberExperienceProfileActivityResultLauncher(OpenDocument()) { uri, _ -> $use }
            """))
        }
        // An array slot set as the picker opens.
        assertEquals(listOf("X.kt:asked"), check("""
            val asked = androidx.compose.runtime.remember { arrayOfNulls<Change>(1) }
            val launcher = rememberExperienceProfileActivityResultLauncher(OpenDocument()) { uri, _ ->
                val change = asked[0] ?: return@rememberExperienceProfileActivityResultLauncher
            }
        """))
        // Through a wrapper's callback.
        assertEquals(listOf("X.kt:picking"), check("""
            var picking by remember { mutableStateOf<ChangeRequest<Slot>?>(null) }
            val pick = rememberPhotoPicker(maxBytes = 1, onPicked = { image -> val request = picking ?: return@rememberPhotoPicker }, onFinished = { picking = null })
        """))
        // A field of a holder kept in remember, delegated to a local.
        assertEquals(listOf("X.kt:kind"), check("""
            val dialogs = remember(path) { DialogState() }
            var kind by dialogs.kindState
            val pick = rememberPhotoPicker(maxBytes = 1, onPicked = { image -> val what = kind
            })
        """))
        // Writes, saved state and the screen's current state are fine.
        assertEquals(emptyList<String>(), check("""
            var busy by remember { mutableStateOf(false) }
            var comment by remember { mutableStateOf("") }
            var cancelled by rememberSaveable { mutableStateOf(false) }
            val launcher = rememberPurposeResultLauncher(OpenDocument()) { uri, _, purpose ->
                if (busy) return@rememberPurposeResultLauncher
                busy = false
                comment = comment + uri
                val wasCancelled = cancelled
                val size = comment.length
            }
        """))
    }

    /**
     * The pickers opened with a purpose (`rememberPurpose...PickerLauncher`) hand it on at every launch (each fallback
     * included) and give it back from every result: one launch that drops it would bring back the toshiaki backup's
     * restore-instead-of-save after a remaking, for that one picker app.
     */
    @Test
    fun thePurposePickersPassThePurposeAtEveryLaunchAndResult() {
        val pickers = sources.filter { source -> Regex("""\bfun\s+rememberPurpose\w+PickerLauncher\s*\(""").containsMatchIn(source.text) }
        assertTrue("the purpose pickers are found", pickers.isNotEmpty())
        val missing = pickers.flatMap { source -> purposeDrops(source.text).map { "${source.name}:$it" } }
        assertEquals("a launch or a result of a purpose picker without its purpose", emptyList<String>(), missing)
    }

    private fun purposeDrops(text: String): List<String> {
        val functions = Regex("""\bfun\s+(rememberPurpose\w+PickerLauncher)\s*\(""").findAll(text).toList()
        assertTrue("purpose pickers found", functions.size >= 2 || text.length < 200)
        return functions.flatMap { function ->
            val bodyOpen = text.indexOf('{', closing(text, text.indexOf('(', function.range.first)))
            val body = text.substring(bodyOpen, closing(text, bodyOpen))
            val launches = Regex("""\b(\w+Launcher\.launch|launchPickerOrNotify)\s*\(""").findAll(body).mapNotNull { call ->
                val open = body.indexOf('(', call.range.first)
                val args = body.substring(open, closing(body, open))
                "${function.groupValues[1]}:${call.groupValues[1]}@$open".takeIf { !Regex("""\bpurpose\b""").containsMatchIn(args) }
            }
            val results = Regex("""\brememberPurposeResultLauncher\s*\(""").findAll(body).mapNotNull { call ->
                val region = lambdas(body, callRegion(body, body.indexOf('(', call.range.first)))
                "${function.groupValues[1]}:result@${call.range.first}".takeIf { Regex("""\bpurpose\b""").findAll(region).count() < 2 }
            }
            // The screen's callback (onImageSelected, currentOnImageSelected, onDirectorySelected) gets it too.
            val handedOn = Regex("""\b((?:current)?[oO]n\w*Selected)\s*\(""").findAll(body).mapNotNull { call ->
                val open = body.indexOf('(', call.range.first)
                val args = body.substring(open, closing(body, open))
                "${function.groupValues[1]}:${call.groupValues[1]}@$open".takeIf { !Regex("""\bpurpose\b""").containsMatchIn(args) }
            }
            val noLaunch = if (Regex("""\b\w+Launcher\.launch\s*\(|launchPickerOrNotify\s*\(""").containsMatchIn(body)) emptyList()
            else listOf("${function.groupValues[1]}:no launch seen")
            (launches + results + handedOn).toList() + noLaunch
        }
    }

    @Test
    fun theRuleFindsAPurposeDroppedAtALaunchOrAResult() {
        val good = """
            fun rememberPurposeXPickerLauncher(on: (String?) -> Unit): (String?) -> Unit {
                val aLauncher = rememberPurposeResultLauncher(Contract()) { uri, session, purpose -> handle(uri, purpose) }
                return { purpose -> aLauncher.launch(input, purpose); launchPickerOrNotify(context, aLauncher, input, purpose = purpose) }
            }
            fun rememberPurposeYPickerLauncher(on: (String?) -> Unit): (String?) -> Unit {
                val bLauncher = rememberPurposeResultLauncher(Contract()) { uri, session, purpose -> handle(uri, purpose) }
                fun handle(uri: Uri, purpose: String?) { onDirectorySelected(uri, purpose) }
                return { purpose -> bLauncher.launch(input, purpose) }
            }
        """
        assertEquals(emptyList<String>(), purposeDrops(blankCommentsAndStrings(good)))
        val droppedAtLaunch = good.replace("aLauncher.launch(input, purpose)", "aLauncher.launch(input)")
        assertEquals(1, purposeDrops(blankCommentsAndStrings(droppedAtLaunch)).size)
        val droppedAtResult = good.replace("purpose -> handle(uri, purpose) }\n                fun handle", "purpose -> handle(uri, null) }\n                fun handle")
        assertEquals(1, purposeDrops(blankCommentsAndStrings(droppedAtResult)).size)
        val droppedAtTheCallback = good.replace("onDirectorySelected(uri, purpose)", "onDirectorySelected(uri, null)")
        assertEquals(1, purposeDrops(blankCommentsAndStrings(droppedAtTheCallback)).size)
    }

    /** MainActivity keeps the results waited for through its own remaking, and in its saved state. */
    @Test
    fun theWaitedResultsOutliveTheActivityThatAskedForThem() {
        val main = sources.single { it.name == "MainActivity.kt" }.text
        val destroy = main.substring(main.indexOf("override fun onDestroy()")).let { it.substring(0, closing(it, it.indexOf('{'))) }
        assertTrue("dropped only when finishing", Regex("""if\s*\(\s*isFinishing\s*(&&\s*!\w+\s*)?\)\s*com\.valoser\.futacha\.shared\.util\.forgetActivityResultsAwaited\(\)""").containsMatchIn(destroy))
        assertTrue("nothing else is dropped at destroy", !Regex("""noteActivityResultReturned""").containsMatchIn(destroy))
        assertTrue("saved", "outState.putIntArray(KEY_AWAITED_RESULT_CODES" in main)
        assertTrue("restored", "savedInstanceState?.getIntArray(KEY_AWAITED_RESULT_CODES)" in main)
    }

    /**
     * A purpose that no longer names a request (the process ended while the other app showed) is told: the font, the
     * wallpaper and the model picked then were dropped with nothing said, and the person picked again and again.
     */
    @Test fun aPickWhoseRequestIsGoneIsTold() {
        val decoders = sources.sumOf { purposeDecode.findAll(it.text).count() }
        assertTrue("found only $decoders reads of a pick's request", decoders >= 3)
        assertEquals(emptyList<String>(), sources.flatMap { source -> untold(source.text).map { "${source.name}: $it" } })
        assertEquals(listOf("decodeFont"), untold("val change = decodeFont(purpose) ?: return@picker\napply(change)"))
        assertEquals(listOf("decodeFont"), untold("val change = decodeFont(purpose)\nif (change == null) { return@picker }\napply(change)"))
        assertEquals(emptyList<String>(), untold("val change = decodeFont(purpose)\nif (change == null) {\n tell(POST_FORM_PICK_LOST)\n return@picker\n}"))
        assertEquals(emptyList<String>(), untold("val request = decodeModel(purpose, store)\nif (request == null && uri != null) error(POST_FORM_PICK_LOST)"))
    }

    private val purposeDecode = Regex("""\bval\s+(\w+)\s*=\s*(decode\w+)\(\s*purpose\b[^()]*\)""")

    /** The reads of a pick's request whose "gone" is not told. */
    private fun untold(code: String): List<String> = purposeDecode.findAll(code).filterNot { read ->
        val gone = Regex("""^\s*if\s*\(\s*${read.groupValues[1]}\s*==\s*null\b[^\n{]*(\{?)""").find(code.substring(read.range.last + 1))
        gone != null && if (gone.groupValues[1].isEmpty()) "PICK_LOST" in gone.value else {
            val open = read.range.last + 1 + gone.range.last
            "PICK_LOST" in code.substring(open, closing(code, open))
        }
    }.map { it.groupValues[2] }.toList()
}
