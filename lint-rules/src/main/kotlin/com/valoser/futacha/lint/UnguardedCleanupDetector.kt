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
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCatchClause
import org.jetbrains.uast.UElement
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UTryExpression

/**
 * A clean-up that can suspend, in a `finally` or in a `catch` that also catches the cancellation (Throwable,
 * CancellationException), runs inside `withContext(NonCancellable)` and is caught there (a `try` with a `catch`, or a
 * `…Catching` call such as `runSuspendCatchingPreservingCancellation`): reached by a cancel, it is stopped at its first
 * suspension and the clean-up is lost; when it fails, its failure replaces the one that brought the code there (a
 * cancel included, which then never reaches its parent). Before, a repository's close skipped its completion at a
 * lock, a saved thread's delete lost its index rewrite and the original failure, a history auto-save left its files
 * behind, and the background refresher's last write stopped every later phase.
 *
 * `withContext(NonCancellable)` itself is the guard, not a clean-up. The shared parts `finallyCleaning`, `cleanUpAfter`
 * and `cleanUpBestEffort` (util/Cleanup.kt) are both guards at once. A call whose only failure is a cancel (a join, or a
 * function marked `OnlyCancelFails`, whose promise is checked here too) and a call that answers with a `Result` (which
 * never throws its failures) need only to be uncancellable.
 */
class UnguardedCleanupDetector : Detector(), SourceCodeScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(UCallExpression::class.java, UMethod::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitMethod(node: UMethod) {
            if (node.uAnnotations.none { it.qualifiedName == ONLY_CANCEL_FAILS }) return
            checkOnlyCancelFails(context, node)
        }

        override fun visitCallExpression(node: UCallExpression) {
            if (!suspends(context, node)) return
            val name = node.methodName.orEmpty()
            if (nonCancellableGuard(context, node) || name in NEVER_SUSPENDS || name in CLEANUP_PARTS) return
            // A catching call is the catch itself; a wrapper (a lock, a time limit) and a call whose only failure is a
            // cancel need only to be uncancellable, what runs in a wrapper is looked at on its own.
            val guard = name.contains("Catching") || name in WRAPPERS || onlyCancelFails(node) || answersWithResult(node)
            val where = cleanupPlace(context, node) ?: return
            val caught = where.caught || guard
            if (where.uncancellable && caught) return
            val missing = listOfNotNull(
                "`withContext(NonCancellable)`".takeUnless { where.uncancellable },
                "a catch (`runSuspendCatchingPreservingCancellation`, or a `try` with a `catch`)".takeUnless { caught },
            ).joinToString(" and ")
            context.report(
                ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
                "`${node.methodName}` is a clean-up that can suspend, in ${where.name}: put it in $missing, so a cancel " +
                    "does not stop it and its failure does not replace the one that brought the code here",
            )
        }
    }

    /**
     * [node] calls a function that answers with a `Result`: it never throws its failures (only a cancel goes on), so it
     * is its own catch.
     */
    private fun answersWithResult(node: UCallExpression): Boolean {
        val element = node.sourcePsi as? org.jetbrains.kotlin.psi.KtElement ?: return false
        val expression = element as? org.jetbrains.kotlin.psi.KtExpression
            ?: element.parent as? org.jetbrains.kotlin.psi.KtExpression ?: return false
        return org.jetbrains.kotlin.analysis.api.analyze(expression) {
            val type = expression.expressionType?.fullyExpandedType
            (type as? org.jetbrains.kotlin.analysis.api.types.KaClassType)?.classId?.asFqNameString() == "kotlin.Result"
        }
    }

    /** [node] calls a function whose only failure is a cancel: a join, or one marked `OnlyCancelFails`. */
    private fun onlyCancelFails(node: UCallExpression): Boolean =
        node.methodName in ONLY_A_CANCEL_ENDS ||
            node.resolve()?.annotations?.any { it.qualifiedName == ONLY_CANCEL_FAILS } == true

    /** A marked function keeps its promise: no throw, and it suspends only in a lock, a join or a marked function. */
    private fun checkOnlyCancelFails(context: JavaContext, method: UMethod) {
        method.accept(object : org.jetbrains.uast.visitor.AbstractUastVisitor() {
            override fun visitThrowExpression(node: org.jetbrains.uast.UThrowExpression): Boolean {
                context.report(ISSUE, node, context.getLocation(node),
                    "`${method.name}` is marked `OnlyCancelFails`: it throws nothing")
                return super.visitThrowExpression(node)
            }

            override fun visitCallExpression(node: UCallExpression): Boolean {
                val allowed = !suspends(context, node) || node.methodName == "withLock" ||
                    nonCancellableGuard(context, node) || node.methodName in NEVER_SUSPENDS || onlyCancelFails(node)
                if (!allowed) {
                    context.report(ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
                        "`${method.name}` is marked `OnlyCancelFails`: it suspends only in a lock, a join or a marked " +
                            "function, and `${node.methodName}` is none of them")
                }
                return super.visitCallExpression(node)
            }
        })
    }

    /** [node] calls a suspend function: a resolved one, or a local function declared `suspend` (Lint resolves no local). */
    private fun suspends(context: JavaContext, node: UCallExpression): Boolean = callSuspends(context, node)

    private class Place(val name: String, val uncancellable: Boolean, val caught: Boolean)

    /**
     * Where [node] runs as a clean-up, with what guards it; null when it is no clean-up. A catch counts only between the
     * call and its finally or catch (a catch around the whole `try` gets the clean-up's failure in place of the first
     * one); an uncancellable block counts anywhere out to the function, also around the whole `try`.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private fun cleanupPlace(context: JavaContext, node: UCallExpression): Place? {
        var uncancellable = false
        var caught = false
        var place: String? = null
        var child: UElement = node
        var at: UElement? = node.uastParent
        while (at != null) {
            when (at) {
                is UMethod -> break
                is ULambdaExpression -> {
                    val call = at.uastParent as? UCallExpression ?: at.uastParent?.uastParent as? UCallExpression ?: break
                    val name = call.methodName.orEmpty()
                    when {
                        nonCancellableGuard(context, call) -> uncancellable = true
                        name in CLEANUP_PARTS -> { uncancellable = true; if (place == null) caught = true }
                        name.contains("Catching") -> if (place == null) caught = true
                        name in RUN_IN_PLACE -> Unit
                        else -> break // another coroutine, or a block that runs later: the clean-up ends here
                    }
                }
                is UTryExpression -> if (place == null) {
                    if (child == at.finallyClause) place = "a finally block"
                    else if (child == at.tryClause && at.catchClauses.isNotEmpty()) caught = true
                }
                // A catch of every failure that throws it on: what runs before the throw is the clean-up.
                is UCatchClause -> if (place == null && catchesCancellation(at) && rethrows(at)) place = "a catch of every failure"
            }
            child = at
            at = at.uastParent
        }
        return place?.let { Place(it, uncancellable, caught) }
    }

    private fun rethrows(clause: UCatchClause): Boolean =
        (clause.body as? org.jetbrains.uast.UBlockExpression)?.expressions?.lastOrNull() is org.jetbrains.uast.UThrowExpression

    private fun catchesCancellation(clause: UCatchClause): Boolean = clause.types.any { type ->
        val name = type.canonicalText
        name == "java.lang.Throwable" || name == "kotlin.Throwable" || name.endsWith("CancellationException")
    }

    /** [call] is `withContext` given a context that holds NonCancellable (by place or by name). */
    private fun nonCancellableGuard(context: JavaContext, call: UCallExpression): Boolean {
        if (call.methodName != "withContext") return false
        val method = call.resolve() ?: return false
        return context.evaluator.computeArgumentMapping(call, method).any { (argument, parameter) ->
            parameter.name == "context" && argument.sourcePsi?.text?.contains("NonCancellable") == true
        }
    }

    companion object {
        private const val ONLY_CANCEL_FAILS = "com.valoser.futacha.shared.util.OnlyCancelFails"

        /** Library calls whose only failure is a cancel: waits for a job to end. */
        private val ONLY_A_CANCEL_ENDS = setOf("join", "cancelAndJoin", "joinAll")

        /** Suspend functions that never suspend: they read the coroutine's own context. */
        private val NEVER_SUSPENDS = setOf("currentCoroutineContext", "ensureActive")

        /** The shared clean-up parts (shared/src/main/kotlin/util/Cleanup.kt): uncancellable, and they keep the first failure. */
        private val CLEANUP_PARTS = setOf("finallyCleaning", "cleanUpAfter", "cleanUpBestEffort")

        /** Suspend wrappers: in a clean-up they need only to be uncancellable. */
        private val WRAPPERS = setOf("withLock", "withTimeout", "withTimeoutOrNull", "coroutineScope", "supervisorScope", "withPermit")

        /** Blocks that run in place, in the clean-up's own coroutine. */
        private val RUN_IN_PLACE = setOf(
            "run", "let", "also", "apply", "with", "use", "withLock", "forEach", "forEachIndexed", "map", "mapNotNull",
            "filter", "onEach", "repeat", "synchronized", "takeIf", "takeUnless", "coroutineScope", "supervisorScope",
            "withTimeout", "withTimeoutOrNull", "withContext", "onSuccess", "onFailure", "getOrElse", "fold",
        )

        val ISSUE: Issue = Issue.create(
            id = "UnguardedCleanup",
            briefDescription = "A clean-up that can suspend is not guarded",
            explanation = """
                A clean-up that can suspend, in a finally or in a catch of every failure, is stopped by a cancel at its \
                first suspension unless it runs in withContext(NonCancellable), and its own failure replaces the failure \
                or the cancel that brought the code there unless it is caught. Put it in withContext(NonCancellable) \
                and catch it (runSuspendCatchingPreservingCancellation, or a try with a catch).
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(UnguardedCleanupDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
