package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A flow a screen shows is collected only while the screen is started (`collectAsStateWithLifecycle`). `collectAsState`
 * keeps collecting while the app is in the background: every background change (a patrol, a watch sync, a download's
 * progress, a store write) updated the screen's state and ran what is worked out from it, with nothing on screen.
 *
 * Read from the code with comments and strings blanked, in every module's production code, in either form of the call
 * (`collectAsState(…)`, `collectAsState<…>(…)`). A collection that must keep `collectAsState` is named in [kept] with
 * why; the app's root files, whose effects read their values whatever screen is shown, are named in [rootFiles].
 */
class LifecycleCollectionArchitectureTest {
    private val sources by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    /** "file:the trimmed line of the collection" that keeps collectAsState, with why. */
    private val kept = mapOf(
        "AnalysisModelComponents.kt:val livePermit by permits.collectAsState(initial = remember(gate, feature) { gate.permit(feature) })" to
            "a cold flow whose every restart (after the import picker) emits a new permit object, which reset the presence " +
            "scan and showed installed models as missing",
    )

    /**
     * The app's root files, decided value by value when the display-only settings moved to the lifecycle: the workers,
     * the notifications, the lock, the folder check and the navigation requests read the values kept there by effects
     * whatever screen is shown (the comment in FutachaAppObservedRuntimeStateSupport.kt names them).
     */
    private val rootFiles = setOf("FutachaApp.kt", "FutachaAppObservedRuntimeStateSupport.kt")

    private fun collections(name: String, text: String): List<String> =
        Regex("""\bcollectAsState\s*[<(]""").findAll(text).map { found ->
            val lineStart = text.lastIndexOf('\n', found.range.first) + 1
            val lineEnd = text.indexOf('\n', found.range.first).let { if (it < 0) text.length else it }
            "$name:" + text.substring(lineStart, lineEnd).trim()
        }.toList()

    @Test fun everyFlowAScreenShowsIsCollectedOnlyWhileStarted() {
        val found = sources.filter { (name, _) -> name !in rootFiles }
            .flatMap { (name, text) -> collections(name, text) }.filter { it !in kept }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun everyKeptCollectionStillExists() {
        val all = sources.flatMap { (name, text) -> collections(name, text) }.toSet()
        assertEquals(emptySet<String>(), kept.keys - all)
        val roots = sources.filter { (name, text) -> name in rootFiles && collections(name, text).isNotEmpty() }.map { it.first }.toSet()
        assertEquals(rootFiles, roots)
    }

    /**
     * The flow each collection collects, from the start of its statement to the call, when it makes a flow right there
     * (`flowOf`, `combine`, `flow { }`, an operator such as `.map { }`) and not inside `remember`: such a flow is a new
     * one at each composition, and its collection starts again each time.
     */
    private fun flowsMadeWhileComposing(name: String, text: String): List<String> =
        Regex("""\bcollectAsState(?:WithLifecycle)?\s*[<(]""").findAll(text).mapNotNull { found ->
            val before = text.substring(maxOf(0, found.range.first - 600), found.range.first)
            val start = Regex("""\b(?:val|var|return)\s|\s=\s""").findAll(before).lastOrNull()?.range?.first ?: return@mapNotNull null
            val collected = before.substring(start)
            val makes = Regex("""\bflowOf\s*[<(]|\bcombine\s*\(|\bflow\s*\{|\.(map|filter|mapNotNull|mapLatest|onEach|catch|distinctUntilChanged|flatMapLatest)\s*[{(]""")
            if (makes.containsMatchIn(collected) && "remember" !in collected) "$name:" + collected.lineSequence().first().trim() else null
        }.toList()

    @Test fun aCollectedFlowIsNotMadeAgainAtEachComposition() {
        val found = sources.flatMap { (name, text) -> flowsMadeWhileComposing(name, text) }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theSecondRuleFindsTheEarlierCode() {
        val earlier = blankCommentsAndStrings(
            """
            val shared by (store?.preferences ?: flowOf(emptyMap<String, String>()))
                .collectAsStateWithLifecycle(emptyMap())
            val kept by remember(store) { store?.preferences ?: flowOf(emptyMap()) }.collectAsStateWithLifecycle(emptyMap())
            val plain by store.preferences.collectAsStateWithLifecycle(emptyMap())
            """.trimIndent()
        )
        assertEquals(listOf("A.kt:val shared by (store?.preferences ?: flowOf(emptyMap<String, String>()))"), flowsMadeWhileComposing("A.kt", earlier))
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = blankCommentsAndStrings(
            """
            val tabs by features.store.tabs.collectAsState(emptyList())
            val rules by store.ngRules.collectAsState<List<Rule>, List<Rule>?>(null)
            // collectAsState in a comment is no collection
            val shown by flow.collectAsStateWithLifecycle()
            val x = "collectAsState("
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "A.kt:val tabs by features.store.tabs.collectAsState(emptyList())",
                "A.kt:val rules by store.ngRules.collectAsState<List<Rule>, List<Rule>?>(null)",
            ),
            collections("A.kt", earlier),
        )
    }
}
