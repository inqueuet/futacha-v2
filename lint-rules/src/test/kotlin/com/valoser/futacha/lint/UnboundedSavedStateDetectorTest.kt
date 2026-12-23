package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.checks.infrastructure.TestMode
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class UnboundedSavedStateDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = UnboundedSavedStateDetector()
    override fun getIssues(): List<Issue> = listOf(UnboundedSavedStateDetector.ISSUE)

    private val compose: TestFile = kotlin(
        """
        package androidx.compose.runtime
        interface State<out T> { val value: T }
        interface MutableState<T> : State<T> { override var value: T }
        interface IntState : State<Int>
        interface MutableIntState : IntState
        fun <T> mutableStateOf(value: T): MutableState<T> = TODO()
        fun mutableIntStateOf(value: Int): MutableIntState = TODO()
        """,
    ).indented()

    private val saveable: TestFile = kotlin(
        """
        package androidx.compose.runtime.saveable
        import androidx.compose.runtime.MutableState
        interface SaverScope
        interface Saver<Original, Saveable : Any> {
            fun SaverScope.save(value: Original): Saveable?
            fun restore(value: Saveable): Original?
        }
        fun <T : Any> rememberSaveable(vararg inputs: Any?, saver: Saver<T, out Any> = TODO(), init: () -> T): T = TODO()
        fun <T> rememberSaveable(vararg inputs: Any?, stateSaver: Saver<T, out Any>, init: () -> MutableState<T>): MutableState<T> = TODO()
        """,
    ).indented()

    private val bounded: TestFile = kotlin(
        """
        package com.valoser.futacha.shared.util
        import androidx.compose.runtime.saveable.*
        interface BoundedSaver<T> : Saver<T, Any>
        object BoundedSavedText : BoundedSaver<String> {
            override fun SaverScope.save(value: String): Any? = value
            override fun restore(value: Any): String? = value as? String
        }
        object PlainText : Saver<String, Any> {
            override fun SaverScope.save(value: String): Any? = value
            override fun restore(value: Any): String? = value as? String
        }
        """,
    ).indented()

    /** The old code's shapes: a search text, a text or none, a list, a value of its own, and a saver with no limit. */
    fun testValuesThatCanGrowWithNoBoundedSaverAreFound() {
        lint().allowMissingSdk().files(
            compose, saveable, bounded,
            kotlin(
                """
                package app
                import androidx.compose.runtime.*
                import androidx.compose.runtime.saveable.rememberSaveable
                import com.valoser.futacha.shared.util.PlainText
                data class Draft(val comment: String)
                fun screen(threadId: String) {
                    val query = rememberSaveable(threadId) { mutableStateOf("") }
                    val error = rememberSaveable { mutableStateOf<String?>(null) }
                    val words = rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
                    val draft = rememberSaveable { mutableStateOf(Draft("")) }
                    val plain = rememberSaveable(stateSaver = PlainText) { mutableStateOf("") }
                }
                """,
            ).indented(),
        ).skipTestModes(TestMode.TYPE_ALIAS).run().expectErrorCount(5)
    }

    fun testValuesThatCannotGrowAndBoundedSaversAreNotFound() {
        lint().allowMissingSdk().files(
            compose, saveable, bounded,
            kotlin(
                """
                package app
                import androidx.compose.runtime.*
                import androidx.compose.runtime.saveable.rememberSaveable
                import com.valoser.futacha.shared.util.BoundedSavedText
                enum class Kind { A, B }
                fun screen(threadId: String) {
                    val open = rememberSaveable { mutableStateOf(false) }
                    val page = rememberSaveable(threadId) { mutableIntStateOf(0) }
                    val count = rememberSaveable { mutableStateOf<Int?>(null) }
                    val kind = rememberSaveable { mutableStateOf(Kind.A) }
                    val query = rememberSaveable(threadId, stateSaver = BoundedSavedText) { mutableStateOf("") }
                    val seed = rememberSaveable { 42L }
                }
                """,
            ).indented(),
        ).skipTestModes(TestMode.TYPE_ALIAS).run().expectClean()
    }

    /** A State of its own with no type argument, and the text field state that saves itself. */
    fun testStatesOfTheirOwnAndTextFieldStatesAreFound() {
        lint().allowMissingSdk().files(
            compose, saveable, bounded,
            kotlin(
                """
                package androidx.compose.foundation.text.input
                class TextFieldState(initialText: String = "")
                fun rememberTextFieldState(initialText: String = ""): TextFieldState = TODO()
                """,
            ).indented(),
            kotlin(
                """
                package app
                import androidx.compose.runtime.*
                import androidx.compose.runtime.saveable.rememberSaveable
                import androidx.compose.foundation.text.input.rememberTextFieldState
                class DraftText(override var value: String) : MutableState<String>
                class Page(override val value: Int) : State<Int>
                fun screen() {
                    val draft = rememberSaveable { DraftText("") }
                    val field = rememberTextFieldState()
                    val page = rememberSaveable { Page(0) }
                }
                """,
            ).indented(),
        ).skipTestModes(TestMode.TYPE_ALIAS).run().expectErrorCount(2)
    }
}
