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
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UMethod

/**
 * A call that can suspend, inside Kotlin's `runCatching`, `mapCatching` or `recoverCatching` (directly, or in an inline
 * block within it): each
 * catches every Throwable, the coroutine's cancellation too, so a cancel becomes a failed `Result` and the work after it
 * goes on as if it had only failed (a cancelled settings save logged an error). Catch it with
 * `runSuspendCatchingPreservingCancellation`, which hands the cancel on. A block that only runs later (a `launch`, a
 * listener) is not part of the catch and is not looked into.
 *
 * The text rule of the same aim (CancellationCatchArchitectureTest) sees a call only by its name, or by a receiver whose
 * type the file writes down: `features.store.savePreference(…)` passed it. Here the call is resolved.
 */
class SuspendInRunCatchingDetector : Detector(), SourceCodeScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(UCallExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitCallExpression(node: UCallExpression) {
            if (!callSuspends(context, node)) return
            if (!insideRunCatching(context, node)) return
            context.report(
                ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
                "`${node.methodName}` can suspend inside a catching block (runCatching, mapCatching, recoverCatching), which " +
                    "turns a cancel into a failure: use runSuspendCatchingPreservingCancellation, mapSuspendCatching or " +
                    "recoverSuspendCatching",
            )
        }
    }

    /** Whether [node] runs within the block of a `runCatching`, through inline blocks only. */
    private fun insideRunCatching(context: JavaContext, node: UCallExpression): Boolean {
        var at: UElement? = node.uastParent
        while (at != null && at !is UMethod) {
            if (at is ULambdaExpression) {
                val call = at.uastParent as? UCallExpression ?: at.uastParent?.uastParent as? UCallExpression ?: return false
                val method = call.resolve()
                if (call.methodName in CATCHING && method?.containingClass?.qualifiedName == "kotlin.ResultKt") return true
                val inline = method != null && (context.evaluator.isInline(method) ||
                    (method.containingClass?.qualifiedName.orEmpty().startsWith("kotlin.") && call.methodName in STDLIB_INLINE))
                if (!inline) return false
            }
            at = at.uastParent
        }
        return false
    }

    companion object {
        /**
         * The standard library's catching blocks: each catches every Throwable, a cancel too. `mapCatching` and
         * `recoverCatching` were taken for blocks that only run in place, so a cancel inside them went by: a journal's
         * set-aside read a cancel as an unreadable record, and a rethrow inside `recoverCatching` was caught again.
         */
        private val CATCHING = setOf("runCatching", "mapCatching", "recoverCatching")

        /** Inline functions of the standard library whose blocks run in place (a compiled one may not say it is inline). */
        private val STDLIB_INLINE = setOf(
            "let", "run", "also", "apply", "with", "takeIf", "takeUnless", "use", "repeat", "forEach", "forEachIndexed",
            "map", "mapNotNull", "mapIndexed", "filter", "filterNot", "flatMap", "any", "all", "none", "first",
            "firstOrNull", "fold", "getOrElse", "getOrPut", "synchronized", "buildList", "buildString", "buildMap",
            "onFailure", "onSuccess", "recover", "sumOf", "count", "associate", "groupBy",
        )

        val ISSUE: Issue = Issue.create(
            id = "SuspendInRunCatching",
            briefDescription = "A call that can suspend inside runCatching",
            explanation = """
                `runCatching` catches every Throwable, the cancellation of the coroutine too: a cancel becomes a failed \
                `Result`, and the code after it goes on as if the call had only failed. Use \
                `runSuspendCatchingPreservingCancellation`, which hands the cancel on.
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(SuspendInRunCatchingDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
