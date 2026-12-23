package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class CuttableSavedTextDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = CuttableSavedTextDetector()
    override fun getIssues(): List<Issue> = listOf(CuttableSavedTextDetector.ISSUE)

    private val savers: TestFile = kotlin(
        "src/com/valoser/futacha/shared/util/BoundedSavedState.kt",
        """
        package com.valoser.futacha.shared.util
        interface Saver<T> { fun save(value: T): Any? }
        object CuttableSavedText : Saver<String> { override fun save(value: String): Any? = cuttableSavedText(value) }
        object BoundedSavedText : Saver<String> { override fun save(value: String): Any? = boundedSavedText(value) }
        fun cuttableSavedText(text: String?): Any? = text
        fun boundedSavedText(text: String?): Any? = text
        """,
    ).indented()

    private val compose: TestFile = kotlin(
        """
        package app
        import com.valoser.futacha.shared.util.Saver
        class State<T>(var value: T)
        fun <T> rememberSaveable(vararg inputs: Any?, stateSaver: Saver<T>, init: () -> State<T>): State<T> = init()
        class Holder(val replyComment: State<String>, val searchQuery: State<String>)
        """,
    ).indented()

    /** The code as it was: the reply body saved by the same cutting saver as the search box, and a body field of a list. */
    fun testABodySavedByTheCuttingSaverIsFound() {
        lint().allowMissingSdk().files(
            savers, compose,
            kotlin(
                """
                package app
                import com.valoser.futacha.shared.util.CuttableSavedText
                import com.valoser.futacha.shared.util.cuttableSavedText
                fun make(threadId: String, comment: String) = Holder(
                    replyComment = rememberSaveable(threadId, stateSaver = CuttableSavedText) { State("") },
                    searchQuery = rememberSaveable(threadId, stateSaver = CuttableSavedText) { State("") },
                )
                fun body() { val name = rememberSaveable(stateSaver = CuttableSavedText) { State("") } }
                fun fields(comment: String) = listOf(cuttableSavedText(comment))
                """,
            ).indented(),
        ).run().expectErrorCount(3)
    }

    fun testSearchAndFilterWordsMayBeCut() {
        lint().allowMissingSdk().files(
            savers, compose,
            kotlin(
                """
                package app
                import com.valoser.futacha.shared.util.BoundedSavedText
                import com.valoser.futacha.shared.util.CuttableSavedText
                import com.valoser.futacha.shared.util.cuttableSavedText
                class Settings(val titleQuery: String)
                fun make(threadId: String) = Holder(
                    replyComment = rememberSaveable(threadId, stateSaver = BoundedSavedText) { State("") },
                    searchQuery = rememberSaveable(threadId, stateSaver = CuttableSavedText) { State("") },
                )
                fun filter() { val threadFilterKeyword = rememberSaveable(stateSaver = CuttableSavedText) { State("") } }
                fun fields(settings: Settings) = listOf(cuttableSavedText(settings.titleQuery))
                """,
            ).indented(),
        ).run().expectClean()
    }

    /**
     * Aliases do not hide the cutting saver: an import under another name, and the saver kept in a search-named value and
     * then given for a body. Each is found where the body is saved.
     */
    fun testAliasesOfTheCuttingSaverAreFound() {
        lint().allowMissingSdk().files(
            savers, compose,
            kotlin(
                """
                package app
                import com.valoser.futacha.shared.util.CuttableSavedText as SearchSaver
                import com.valoser.futacha.shared.util.cuttableSavedText as keepSearch
                import com.valoser.futacha.shared.util.CuttableSavedText
                val searchSaver = CuttableSavedText
                fun screen(): Holder {
                    val replyComment = rememberSaveable(stateSaver = SearchSaver) { State("") }
                    val replyName = rememberSaveable(stateSaver = searchSaver) { State("") }
                    val saved = keepSearch("body")
                    return Holder(replyComment, replyName)
                }
                """,
            ).indented(),
        ).run().expectErrorCount(3)
    }
}
