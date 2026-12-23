package com.valoser.futacha.lint

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFinallySection
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/**
 * Whether nobody reads the value of an expression: the one answer the checks of a dropped value share
 * (FailureReadOnlyOnSuccess, UncheckedPreferencesCommit). Each wrote its own once, and each stopped at a lambda: a value
 * dropped inside `withContext { }`, `withLock { }` or `run { }`, or as the last line of a lambda that returns Unit
 * (`scope.launch { editor.commit() }`), was taken as read.
 *
 * The value is followed up while something only carries it: parentheses, the selector of a chain, a chain call named
 * by [passesOn] (one that gives the same value on, as `onSuccess`), the branches of if, when and try, the last line of a
 * lambda that does not return Unit, and a call that hands its lambda's value back ([HANDING_BACK], any name holding
 * "Catching"). It is dropped as a statement that is not the last of its block, as the last line of a function's block
 * body, of a lambda that returns Unit, of a finally block or of a loop's body. Anything else reads it (an argument, an
 * assignment, a `val`, `val _ =` included, which a check may treat on its own, a return).
 *
 * DroppedOutcomeOfARequestDetector follows the same steps with one more: a call that gives Unit throws its failure on,
 * and is dropped only once a catching wrapper turns it into a Result.
 */
object ValueUse {
    /** Calls whose value is their lambda's (or a Result of it); also any name holding "Catching" (runCatching and ours). */
    val HANDING_BACK = setOf(
        "run", "let", "with", "withContext", "withTimeout", "withTimeoutOrNull", "coroutineScope", "supervisorScope",
        "runInterruptible", "withLock", "use", "NonCancellable",
    )

    @Suppress("CyclomaticComplexMethod", "ReturnCount", "LongMethod")
    fun dropped(start: KtExpression, passesOn: (String) -> Boolean = { false }): Boolean {
        var element: PsiElement = start
        while (true) {
            val parent = element.parent ?: return false
            element = when (parent) {
                is KtParenthesizedExpression -> parent
                is KtQualifiedExpression -> when {
                    parent.selectorExpression == element -> parent
                    parent.receiverExpression == element -> {
                        val selector = (parent.selectorExpression as? KtCallExpression)?.calleeExpression?.text
                            ?: parent.selectorExpression?.text
                        if (selector != null && passesOn(selector)) parent else return false
                    }
                    else -> return false
                }
                is KtBlockExpression -> {
                    if (parent.statements.lastOrNull() != element) return true
                    when (val owner = parent.parent) {
                        is KtFunctionLiteral -> if (returnsUnit(owner)) return true else (owner.parent as? KtLambdaExpression) ?: return false
                        is KtDeclarationWithBody -> return true
                        is KtFinallySection -> return true
                        is KtContainerNodeForControlStructureBody, is KtTryExpression, is KtCatchClause, is KtWhenEntry -> owner
                        else -> return false
                    }
                }
                is KtContainerNodeForControlStructureBody -> if (parent.parent is KtLoopExpression) return true else parent
                is KtIfExpression -> if (element is KtContainerNodeForControlStructureBody) parent else return false
                is KtWhenEntry -> if (element == parent.expression) parent else return false
                is KtWhenExpression -> if (element is KtWhenEntry) parent else return false
                is KtCatchClause, is KtTryExpression -> parent
                is KtFinallySection -> return true
                is KtLambdaArgument, is KtValueArgumentList ->
                    if (element is KtLambdaExpression || element is KtValueArgument) parent else return false
                is KtValueArgument -> if (element is KtLambdaExpression) parent else return false
                is KtCallExpression ->
                    if ((element is KtLambdaArgument || element is KtValueArgumentList) && handsBack(parent)) parent else return false
                else -> return false
            }
        }
    }

    /** The called function's own name (an alias import of it is the same function). */
    fun calledName(call: KtCallExpression): String? =
        call.calleeExpression?.references?.firstNotNullOfOrNull { it.resolve() as? PsiNamedElement }?.name
            ?: call.calleeExpression?.text

    fun handsBack(call: KtCallExpression): Boolean {
        val name = calledName(call) ?: return false
        return name in HANDING_BACK || name.contains("Catching")
    }

    fun returnsUnit(literal: KtFunctionLiteral): Boolean = analyze(literal) {
        literal.symbol.returnType.isUnitType
    }
}
