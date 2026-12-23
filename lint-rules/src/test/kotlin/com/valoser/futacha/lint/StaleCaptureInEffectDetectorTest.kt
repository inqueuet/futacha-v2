package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class StaleCaptureInEffectDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = StaleCaptureInEffectDetector()
    override fun getIssues(): List<Issue> = listOf(StaleCaptureInEffectDetector.ISSUE)

    private val compose: TestFile = kotlin(
        """
        package ui
        interface Scope
        interface DisposableScope { fun onDispose(f: () -> Unit): Any = Any() }
        interface State<T> { val value: T }
        operator fun <T> State<T>.getValue(thisRef: Any?, property: Any?): T = value
        fun LaunchedEffect(vararg keys: Any?, block: suspend Scope.() -> Unit) {}
        fun DisposableEffect(vararg keys: Any?, effect: DisposableScope.() -> Any) {}
        fun <T> rememberUpdatedState(value: T): State<T> = object : State<T> { override val value = value }
        class Bus { fun register(owner: Any, f: (Int) -> Unit) {} }
        class Flow { suspend fun collect(f: (Boolean) -> Unit) {} }
        suspend fun pause() {}
        inline fun eachOf(vararg items: Int, f: (Int) -> Unit) { for (i in items) f(i) }
        fun named(onOpen: Int) {}
        inline fun <T> remember(vararg keys: Any?, calculation: () -> T): T = calculation()
        class Link(val onAdd: (String) -> Unit, val onEdit: (Int) -> Unit)
        class Holder { fun screen(f: ((Int) -> Unit)?) {} }
        """,
    ).indented()

    /** The audit's forms: a local function, a function value and a parameter called after the start; a callback's data. */
    fun testFunctionsOfTheStartingCompositionAreFound() {
        lint().allowMissingSdk().files(
            compose,
            kotlin(
                """
                package app
                import ui.*
                fun screen(onOpen: (Int) -> Unit, previous: String?, bus: Bus, locks: Flow, speaker: Any) {
                    fun move(delta: Int) { onOpen(delta) }
                    val stop: () -> Unit = { println(speaker) }
                    val scroll = { d: Int -> println(d + speaker.hashCode()) }
                    DisposableEffect(bus) {
                        bus.register(this) { d -> move(d); scroll(d); println(previous) }
                        onDispose { }
                    }
                    LaunchedEffect(locks) { locks.collect { unlocked -> if (!unlocked) stop() } }
                    LaunchedEffect(Unit) { pause(); onOpen(1) }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(5)
    }

    /** Keys, rememberUpdatedState, the effect's own values, a lambda's own parameter and a start-time read are left. */
    fun testCurrentReadsAreLeft() {
        lint().allowMissingSdk().files(
            compose,
            kotlin(
                """
                package app
                import ui.*
                fun screen(onOpen: (Int) -> Unit, previous: String?, bus: Bus, tabKey: String, held: State<(Int) -> Unit>) {
                    val heldOpen by held
                    val latestOpen by rememberUpdatedState(onOpen)
                    val latestPrevious by rememberUpdatedState(previous)
                    DisposableEffect(bus) {
                        val own = { d: Int -> println(d) }
                        bus.register(this) { d -> latestOpen(d); own(d); println(latestPrevious) }
                        onDispose { }
                    }
                    DisposableEffect(bus, previous) { bus.register(this) { println(previous) }; onDispose { } }
                    LaunchedEffect(onOpen) { onOpen(1) }
                    LaunchedEffect(tabKey) { println(tabKey) }
                    LaunchedEffect(Unit) { onOpen(0); pause() }
                    LaunchedEffect(Unit) { eachOf(1) { onOpen(it) }; pause() }
                    // A wait in another branch does not run before it.
                    LaunchedEffect(tabKey) { when (tabKey) { "a" -> pause(); else -> onOpen(2) } }
                    LaunchedEffect(tabKey) { if (tabKey == "a") pause() else onOpen(3) }
                    // The name of a named argument is no read.
                    LaunchedEffect(tabKey) { pause(); named(onOpen = 4) }
                    DisposableEffect(tabKey) { println(tabKey); onDispose { } }
                    // A value read through a holder at each read is current.
                    LaunchedEffect(Unit) { pause(); heldOpen(5) }
                    // A local function that reads only current values is the same in every composition.
                    fun openHeld(delta: Int) { heldOpen(delta); println(tabKey) }
                    LaunchedEffect(tabKey) { pause(); openHeld(6) }
                    // A member called after a dot is not the local function of the same name.
                    fun register(delta: Int) { onOpen(delta) }
                    DisposableEffect(bus) { onDispose { bus.register(this) { } } }
                    // A holder with an identity of its own is the same object later.
                    DisposableEffect(tabKey) { bus.register(this) { println(bus) }; onDispose { } }
                }
                """,
            ).indented(),
        ).run().expectClean()
    }

    /** What remember keeps (a lambda, an object given a function) and a function an effect hands on hold an old one. */
    fun testKeptAndHandedOnFunctionsAreFound() {
        lint().allowMissingSdk().files(
            compose,
            kotlin(
                """
                package app
                import ui.*
                fun screen(items: List<String>, edit: (Int) -> Unit, notify: (String) -> Unit, holder: Holder) {
                    val link = remember(items) { Link(onAdd = { notify(it) }, onEdit = edit) }
                    DisposableEffect(holder) { holder.screen(edit); onDispose { holder.screen(null) } }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(3)
    }

    /** A function called while remember makes its value, a key, and a function read through a holder are left. */
    fun testRememberMadeWithCurrentFunctionsIsLeft() {
        lint().allowMissingSdk().files(
            compose,
            kotlin(
                """
                package app
                import ui.*
                fun screen(items: List<String>, edit: (Int) -> Unit, notify: (String) -> Unit, label: (String) -> String) {
                    val latestEdit by rememberUpdatedState(edit)
                    val latestNotify by rememberUpdatedState(notify)
                    val labels = remember(items) { items.map { label(it) } }
                    val link = remember(items) { Link(onAdd = { latestNotify(it) }, onEdit = { latestEdit(it) }) }
                    val keyed = remember(items, edit) { Link(onAdd = { }, onEdit = edit) }
                }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
