package com.valoser.futacha.lint

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiMethod
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.uast.UCallExpression

/**
 * A `Result` read only through `onSuccess { }` throws its failure away (CLAUDE.md, asynchronous 4): the compiler's
 * check of unread values takes `onSuccess` as read, since it hands the same Result on. A chain whose value nobody reads
 * and in which nothing reads the failure (`onFailure`, `fold`, `getOrThrow`, `getOrElse`, `exceptionOrNull`, `isFailure`,
 * `recover`) is an error. A failure given up on purpose is written `val _ =` next to the reason.
 *
 * The archive reports' switch on the settings screens saved with `runCatching { save() }.onSuccess { … }`: a save that
 * failed left the switch as it was and said nothing.
 */
class FailureReadOnlyOnSuccessDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("onSuccess")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        if (method.containingClass?.qualifiedName != RESULT_FUNCTIONS) return
        val call = node.sourcePsi as? KtCallExpression ?: return
        var outer: KtExpression = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call } ?: return
        while (true) {
            val parent = outer.parent
            outer = when {
                parent is KtQualifiedExpression && parent.receiverExpression == outer -> {
                    // Said once per chain, at its last onSuccess.
                    if ((parent.selectorExpression as? KtCallExpression)?.calleeExpression?.text == "onSuccess") return
                    parent
                }
                parent is KtParenthesizedExpression -> parent
                else -> break
            }
        }
        if (FAILURE_READS.any { it in chainCalls(outer) }) return
        if (!ValueUse.dropped(outer)) return
        context.report(
            ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
            "The failure of this Result is thrown away: `onSuccess` reads the success alone. Read the failure " +
                "(`onFailure`, `getOrThrow`, `fold`), or write `val _ =` with why it may be dropped",
        )
    }

    /** The names called along the chain [outer] ends: `a.b().c { }` gives b and c (and a's own call, if any). */
    private fun chainCalls(outer: KtExpression): Set<String> {
        val names = mutableSetOf<String>()
        var element: KtExpression? = outer
        while (element != null) {
            element = when (element) {
                is KtParenthesizedExpression -> element.expression
                is KtQualifiedExpression -> {
                    (element.selectorExpression as? KtCallExpression)?.calleeExpression?.text?.let(names::add)
                    element.receiverExpression
                }
                is KtCallExpression -> { element.calleeExpression?.text?.let(names::add); null }
                else -> null
            }
        }
        return names
    }

    companion object {
        private const val RESULT_FUNCTIONS = "kotlin.ResultKt"

        /** Calls that read a Result's failure (or throw it on). */
        val FAILURE_READS = setOf(
            "onFailure", "fold", "getOrThrow", "getOrElse", "exceptionOrNull", "isFailure", "recover", "recoverCatching",
        )

        val ISSUE: Issue = Issue.create(
            id = "FailureReadOnlyOnSuccess",
            briefDescription = "A Result's failure is thrown away by reading it only through onSuccess",
            explanation = "`onSuccess { }` acts on the success alone and gives the same Result on; when nothing in the " +
                "chain reads the failure and the value is not read, a failure (a save, an erase, a send that did not " +
                "happen) is silent. Read it with onFailure, getOrThrow or fold, or write `val _ =` with the reason.",
            category = Category.CORRECTNESS,
            priority = 9,
            severity = Severity.ERROR,
            implementation = Implementation(FailureReadOnlyOnSuccessDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
