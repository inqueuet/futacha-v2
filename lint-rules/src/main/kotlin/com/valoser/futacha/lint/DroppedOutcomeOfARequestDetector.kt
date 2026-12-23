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
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement

/**
 * The answer of a person's request (a function marked @OutcomeOfARequest: an erase, a send, a post) is never thrown away.
 * The compiler's MustUseReturnValues already fails a call left unread in a marked file, but takes `val _ =` as read, and
 * a lambda's last value becomes Unit without a word. This check knows the called function by its declaration (an alias
 * import, an extension, a call from another module are the same) and follows the value up: through `runCatching { }` and
 * other lambdas, `getOrNull()` and the like (which drop the failure), `onSuccess { }` and the like (which act on the
 * success alone and hand the same answer on), parentheses and the branches of if, when and try.
 * It fails the value when it reaches `val _ =`, a statement whose value nobody reads, or a lambda that returns Unit.
 *
 * A failure that travels as an exception (a function that gives Unit or a count, or a Result opened by `getOrThrow()`)
 * is thrown away by a `catch` around it that does nothing: an empty block, or one that only names Unit. Until
 * 2026-12-21 such a catch let `try { erase() } catch (_: Exception) { }` through.
 */
class DroppedOutcomeOfARequestDetector : Detector(), SourceCodeScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(UCallExpression::class.java)

    override fun createUastHandler(context: JavaContext): com.android.tools.lint.client.api.UElementHandler =
        object : com.android.tools.lint.client.api.UElementHandler() {
            override fun visitCallExpression(node: UCallExpression) {
                val method = node.resolve() ?: return
                if (method.annotations.none { it.qualifiedName == ANNOTATION } &&
                    context.evaluator.getAnnotation(method, ANNOTATION) == null
                ) return
                val call = node.sourcePsi as? KtCallExpression ?: return
                val start: KtExpression = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call } ?: call
                // A count marked @IgnorableReturnValue is no answer: such a function throws its failure, as one giving Unit.
                val countOnly = method.annotations.any { it.qualifiedName?.endsWith(".IgnorableReturnValue") == true }
                val throwsItsFailure = countOnly || returnsUnitValue(start)
                val where = droppedAt(start, throwsItsFailure)
                    ?: (if (throwsItsFailure || opensItsFailure(start)) emptyCatchAround(call) else null)
                    ?: return
                context.report(
                    ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
                    "`${node.methodName}` answers what the person asked for: its answer is thrown away $where. " +
                        "Tell it or act on it (a failure, a refusal, an unknown result each have their place)",
                )
            }
        }

    /**
     * Where the value of [start] is thrown away, or null when something reads it. A call that [throwsItsFailure] (it gives
     * Unit) has nothing to throw away until a catching wrapper turns its failure into a Result: from there on that
     * Result is its answer and is followed the same way.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount", "LongMethod")
    private fun droppedAt(start: KtExpression, throwsItsFailure: Boolean): String? {
        var element: PsiElement = start
        var thrown = throwsItsFailure
        fun dropped(where: String): String? = if (thrown) null else where
        while (true) {
            val parent = element.parent ?: return null
            element = when (parent) {
                is KtProperty -> return if (parent.initializer == element && parent.name == "_") dropped("by `val _ =`") else null
                is KtParenthesizedExpression -> parent
                is KtQualifiedExpression -> {
                    if (parent.receiverExpression != element) return null
                    val selector = (parent.selectorExpression as? KtCallExpression)?.calleeExpression?.text
                        ?: parent.selectorExpression?.text
                    if (selector in DROPPING_READS || selector in PASSING_ON) parent else return null
                }
                is KtBlockExpression -> {
                    if (parent.statements.lastOrNull() != element) return dropped("as a statement")
                    when (val owner = parent.parent) {
                        is KtFunctionLiteral -> {
                            if (!thrown && returnsUnit(owner)) return "as the last line of a lambda that returns Unit"
                            (owner.parent as? KtLambdaExpression) ?: return null
                        }
                        is KtDeclarationWithBody -> return dropped("as the last statement of a function")
                        is KtFinallySection -> return dropped("in a finally block")
                        is KtContainerNodeForControlStructureBody, is KtTryExpression, is KtCatchClause, is KtWhenEntry -> owner
                        else -> return null
                    }
                }
                // The body of an if (its value is the if's), of a loop (its value is thrown away).
                is KtContainerNodeForControlStructureBody ->
                    if (parent.parent is KtLoopExpression) return dropped("in a loop") else parent
                is KtIfExpression -> if (element is KtContainerNodeForControlStructureBody) parent else return null
                is KtWhenEntry -> if (element == parent.expression) parent else return null
                is KtWhenExpression -> if (element is KtWhenEntry) parent else return null
                is KtCatchClause -> parent
                is KtTryExpression -> parent
                is KtFinallySection -> return dropped("in a finally block")
                // A lambda passed on: its value is the value of the call it is passed to (runCatching, run, let).
                is KtLambdaArgument, is KtValueArgumentList ->
                    if (element is KtLambdaExpression || element is KtValueArgument) parent else return null
                is KtValueArgument -> if (element is KtLambdaExpression) parent else return null
                // Only a call that hands the lambda's value back (runCatching, run, withContext) passes it on; any other
                // call it is given to reads it (a helper that turns each failure into an exception).
                is KtCallExpression ->
                    if ((element is KtLambdaArgument || element is KtValueArgumentList) && handsBack(parent)) {
                        // A catching wrapper holds the failure in its Result: that is the answer from here on.
                        if (calledName(parent)?.contains("Catching") == true) thrown = false
                        (parent.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == parent } ?: parent
                    } else {
                        return null
                    }
                else -> return null
            }
        }
    }

    /** The answer is opened at once with `getOrThrow()`: its failure goes on as an exception. */
    private fun opensItsFailure(start: KtExpression): Boolean {
        var answer: PsiElement = start
        while (answer.parent is KtParenthesizedExpression) answer = answer.parent
        val parent = answer.parent as? KtQualifiedExpression ?: return false
        return parent.receiverExpression == answer &&
            (parent.selectorExpression as? KtCallExpression)?.calleeExpression?.text == "getOrThrow"
    }

    /**
     * "in a catch that does nothing" when a `try` whose block holds [call] (within the same function, or a lambda that
     * runs in place: run, withContext, runCatching and the like) has a catch clause that does nothing and is not for a
     * cancellation alone; else null. A lambda handed to anything else (a launch, a listener) runs elsewhere, and a try
     * around it catches nothing of it.
     */
    private fun emptyCatchAround(call: KtCallExpression): String? {
        var element: PsiElement = call
        while (true) {
            val parent = element.parent ?: return null
            // A lambda is a declaration with a body too: it is asked first, or no lambda would ever be gone through.
            when (parent) {
                is KtFunctionLiteral -> {
                    val lambda = parent.parent as? KtLambdaExpression ?: return null
                    val holder = (lambda.parent as? KtValueArgument ?: lambda.parent as? KtLambdaArgument)
                    val owner = (holder?.parent as? KtValueArgumentList)?.parent as? KtCallExpression
                        ?: holder?.parent as? KtCallExpression ?: return null
                    if (!handsBack(owner)) return null
                }
                is KtDeclarationWithBody -> return null
                is KtTryExpression -> if (element == parent.tryBlock && parent.catchClauses.any(::doesNothing)) {
                    return "in a catch that does nothing"
                }
            }
            element = parent
        }
    }

    private fun doesNothing(clause: KtCatchClause): Boolean {
        val type = clause.catchParameter?.typeReference?.text.orEmpty()
        if (type.endsWith("CancellationException")) return false
        val statements = (clause.catchBody as? KtBlockExpression)?.statements ?: return false
        return statements.all { it.text.trim() == "Unit" }
    }

    /** Whether the call gives Unit (a suspend function's Java type is Object, so Kotlin's own type is asked). */
    private fun returnsUnitValue(start: KtExpression): Boolean = analyze(start) {
        start.expressionType?.isUnitType == true
    }

    private fun returnsUnit(literal: KtFunctionLiteral): Boolean = ValueUse.returnsUnit(literal)

    private fun calledName(call: KtCallExpression): String? = ValueUse.calledName(call)

    private fun handsBack(call: KtCallExpression): Boolean = ValueUse.handsBack(call)

    companion object {
        const val ANNOTATION = "com.valoser.futacha.shared.util.OutcomeOfARequest"

        /** Calls whose value is their lambda's (or a Result of it); with any name holding "Catching" (runCatching and ours). */
        val HANDING_BACK = ValueUse.HANDING_BACK

        /** Reads of a Result that drop its failure: through them the answer is still thrown away. */
        val DROPPING_READS = setOf("getOrNull", "getOrDefault", "isSuccess", "isFailure")

        /**
         * Calls that act on the success alone and give the same answer on (a failure passes them untouched): after
         * them the answer still has to be read. `runCatching { erase() }.onSuccess { shown = 0 }` left as a statement
         * throws the failure away as surely as `val _ =`.
         */
        val PASSING_ON = setOf("onSuccess", "map", "also", "apply")

        val ISSUE: Issue = Issue.create(
            id = "DroppedOutcomeOfARequest",
            briefDescription = "The answer of a person's request is thrown away",
            explanation = "A function marked @OutcomeOfARequest answers whether an erase, a send or a post the person " +
                "asked for happened. Throwing the answer away (`val _ =`, runCatching, getOrNull, a lambda returning " +
                "Unit) shows the person nothing when it failed or is not known. Tell it or act on it.",
            category = Category.CORRECTNESS,
            priority = 9,
            severity = Severity.ERROR,
            implementation = Implementation(DroppedOutcomeOfARequestDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
