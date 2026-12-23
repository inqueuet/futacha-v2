package com.valoser.futacha.lint

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UReferenceExpression

/**
 * A saved text that may be cut after the process is killed (CuttableSavedText, cuttableSavedText) is a search or filter
 * word, typed again at no loss; every other text (a body, a name, an id, a URL) is saved never cut (BoundedSavedText,
 * boundedSavedText). A reply body was saved by the same cutting saver as the search box and came back cut at 2,000
 * characters as if whole.
 *
 * The name saved decides: the property or named argument the `rememberSaveable` goes into, or the value given to
 * cuttableSavedText, must name a search, filter, query or keyword. The saver goes straight into the saver argument of
 * the call that uses it, never into a value of its own: kept in `val searchSaver`, it passed the name check there and
 * was then given for a body. Lint follows import aliases (`as SearchSaver`) by itself.
 */
class CuttableSavedTextDetector : Detector(), SourceCodeScanner {
    override fun getApplicableReferenceNames(): List<String> = listOf("CuttableSavedText")
    override fun getApplicableMethodNames(): List<String> = listOf("cuttableSavedText")

    override fun visitReference(context: JavaContext, reference: UReferenceExpression, referenced: PsiElement) {
        val qualified = (referenced as? com.intellij.psi.PsiClass)?.qualifiedName ?: return
        if (qualified != "$PACKAGE.CuttableSavedText") return
        val argument = reference.sourcePsi?.parent as? KtValueArgument
        if (argument?.getArgumentName()?.asName?.asString() !in SAVER_ARGUMENTS) {
            context.report(
                ISSUE, reference, context.getLocation(reference),
                "Give `CuttableSavedText` straight as the `stateSaver` of the `rememberSaveable` that uses it: kept in a " +
                    "value of its own, its use is not checked",
            )
            return
        }
        val name = savedName(reference.sourcePsi) ?: "(no name)"
        if (!SEARCH_WORD.containsMatchIn(name)) report(context, reference, name)
    }

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        if (method.containingClass?.qualifiedName?.startsWith(PACKAGE) != true) return
        if (context.file.name == DEFINED_IN) return // the role's own saver, which gives on what it was given
        val given = node.valueArguments.firstOrNull()?.sourcePsi?.text ?: "(nothing)"
        if (!SEARCH_WORD.containsMatchIn(given)) report(context, node, given)
    }

    /** The name the saved value goes into: the nearest named argument (other than the saver's own) or property. */
    private fun savedName(start: PsiElement?): String? {
        var element = start
        while (element != null) {
            when (element) {
                is KtValueArgument -> element.getArgumentName()?.asName?.asString()?.takeIf { it != "stateSaver" }?.let { return it }
                is KtProperty -> return element.name
            }
            element = element.parent
        }
        return null
    }

    private fun report(context: JavaContext, node: UElement, name: String) {
        context.report(
            ISSUE, node, context.getLocation(node),
            "`$name` is not a search or filter word: save it never cut (`BoundedSavedText` / `boundedSavedText`)",
        )
    }

    companion object {
        private const val PACKAGE = "com.valoser.futacha.shared.util"
        private const val DEFINED_IN = "BoundedSavedState.kt"
        private val SEARCH_WORD = Regex("(?i)search|filter|query|keyword")
        private val SAVER_ARGUMENTS = setOf("stateSaver", "saver")

        val ISSUE: Issue = Issue.create(
            id = "CuttableSavedText",
            briefDescription = "A text that must not be lost is saved by the cutting saver",
            explanation = """
                CuttableSavedText and cuttableSavedText give back only the first 2,000 characters after the process \
                was killed. That is right for a search or filter word, which is typed again, and wrong for anything \
                else: a body came back cut as if whole. Save every other text with BoundedSavedText or \
                boundedSavedText, which keep a long text whole in a private file and say so when they cannot.
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(CuttableSavedTextDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
