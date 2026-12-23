package com.valoser.futacha.lint

import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectLiteralExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UMethod

/**
 * A composable named `remember…` promises a value kept across compositions. Returning a lambda, an anonymous object or a
 * reference made right there gives a new one each composition instead: a caller that keys a `remember` or an effect on it
 * (as the name invites) restarts that every time (a picture saver took its screen steps away and gave them back at each
 * recomposition, with a moment between where none were there).
 *
 * Read from the Kotlin syntax: each value the function returns (its expression body, a `return` of its own, or the last
 * expression of its body), when it is a lambda, an object literal or a callable reference, is reported. Make it with
 * `remember(…) { … }`, keyed on what it reads, with `rememberUpdatedState` for the functions it calls.
 */
class FreshValueFromRememberDetector : Detector(), SourceCodeScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(UMethod::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitMethod(node: UMethod) {
            val function = node.sourcePsi as? KtNamedFunction ?: return
            val name = function.name ?: return
            if (!name.startsWith("remember") || name.length == "remember".length || !name["remember".length].isUpperCase()) return
            if (function.annotationEntries.none { it.shortName?.asString() == "Composable" }) return
            for (returned in returnedValues(function)) {
                val value = KtPsiUtil.safeDeparenthesize(returned)
                if (value !is KtLambdaExpression && value !is KtObjectLiteralExpression && value !is KtCallableReferenceExpression) continue
                context.report(
                    ISSUE, value, context.getLocation(value),
                    "`$name` returns a new ${kindOf(value)} at each composition: make it with `remember(…) { … }` (and " +
                        "`rememberUpdatedState` for the functions it calls), so a key or an effect on it does not restart",
                )
            }
        }
    }

    private fun kindOf(value: KtExpression): String = when (value) {
        is KtLambdaExpression -> "lambda"
        is KtObjectLiteralExpression -> "object"
        else -> "function reference"
    }

    /** What [function] returns: its expression body, the `return`s of its own, and the last expression of its body. */
    private fun returnedValues(function: KtNamedFunction): List<KtExpression> {
        val body = function.bodyExpression ?: return emptyList()
        if (body !is KtBlockExpression) return listOf(body)
        val returns = body.collectDescendantsOfType<KtReturnExpression>()
            .filter { it.getTargetLabel() == null && owner(it) === function }
            .mapNotNull { it.returnedExpression }
        return returns + listOfNotNull(body.statements.lastOrNull()?.takeIf { it !is KtReturnExpression && function.hasDeclaredReturnType() })
    }

    /** The function a `return` leaves: the nearest enclosing named function (a lambda's `return` leaves that too). */
    private fun owner(element: PsiElement): KtFunction? {
        var current: PsiElement? = element.parent
        while (current != null) {
            if (current is KtNamedFunction) return current
            current = current.parent
        }
        return null
    }

    companion object {
        @JvmField
        val ISSUE: Issue = Issue.create(
            id = "FreshValueFromRemember",
            briefDescription = "A remember… function returns a new lambda or object at each composition",
            explanation = """
                A composable named remember… is expected to give the same value until what it depends on changes. A lambda, \
                an object literal or a function reference returned straight from it is new at each composition, so a \
                remember or an effect keyed on it restarts every time. Make it with remember(…) { … } keyed on what it \
                reads, and read the functions it calls through rememberUpdatedState.
            """,
            category = Category.CORRECTNESS,
            priority = 6,
            severity = Severity.ERROR,
            implementation = Implementation(FreshValueFromRememberDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
