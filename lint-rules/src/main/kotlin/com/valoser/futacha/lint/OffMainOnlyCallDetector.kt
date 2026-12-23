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
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifierListOwner
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParenthesizedExpression
import org.jetbrains.uast.UQualifiedReferenceExpression

/**
 * A function marked `@OffMainOnly` (shared/src/main/kotlin/util/OffMainOnly.kt) is called, or handed on as a reference,
 * only where the code is known to run off the main thread: in the block of a `withContext`, `runInterruptible`,
 * `launch` or `async` given a dispatcher that is not the main one, in a lambda of a flow chain that ends in a
 * `flowOn(...)` with such a dispatcher, or in another function marked `@OffMainOnly`. Anywhere else (a composable, an
 * effect, a screen's scope, a suspend function that does not switch) it may run on the main thread.
 *
 * The nearest switch decides: a block inside a background switch that goes back to the main thread
 * (`withContext(Dispatchers.Main)`, a post to a looper) or onto a scope of its own (`scope.launch { }`, whose
 * dispatcher is the scope's) is not off the main thread for being inside the background one. Until 2026-12-21 the walk
 * went on past such a block to the background switch around it.
 */
class OffMainOnlyCallDetector : Detector(), SourceCodeScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> =
        listOf(UCallExpression::class.java, UCallableReferenceExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitCallExpression(node: UCallExpression) {
            val method = node.resolve() ?: return
            check(context, node, method, node.methodName ?: method.name)
        }

        override fun visitCallableReferenceExpression(node: UCallableReferenceExpression) {
            val method = node.resolve() as? PsiMethod ?: return
            check(context, node, method, node.callableName)
        }
    }

    private fun check(context: JavaContext, node: UElement, method: PsiMethod, name: String) {
        if (!marked(method)) return
        if (offMain(context, node)) return
        context.report(
            ISSUE, node, context.getLocation(node),
            "`$name` is marked `@OffMainOnly`: call it inside `withContext` (or `runInterruptible`, `launch`, `async`) " +
                "with a background dispatcher, a flow chain ending in `flowOn`, or another `@OffMainOnly` function",
        )
    }

    private fun marked(owner: PsiModifierListOwner): Boolean =
        owner.annotations.any { it.qualifiedName == MARK || it.qualifiedName?.endsWith(".OffMainOnly") == true }

    /** Some enclosing block of [node] runs off the main thread. */
    private fun offMain(context: JavaContext, node: UElement): Boolean {
        var at: UElement? = node.uastParent
        while (at != null) {
            when (at) {
                is UMethod -> return marked(at.javaPsi)
                is ULambdaExpression -> {
                    val call = unwrapped(at.uastParent) as? UCallExpression ?: unwrapped(unwrapped(at.uastParent)?.uastParent) as? UCallExpression
                    if (call != null && (switchesAway(call) || inFlowEndingOffMain(call) || toAnOffMainBlock(context, call, at))) return true
                    if (call != null && switchesElsewhere(call)) return false
                }
            }
            at = at.uastParent
        }
        return false
    }

    /** [call] is a switch whose dispatcher argument is not the main one. */
    private fun switchesAway(call: UCallExpression): Boolean {
        if (call.methodName !in SWITCHES) return false
        val dispatcher = call.valueArguments.firstOrNull { it !is ULambdaExpression } ?: return false
        return backgroundDispatcher(dispatcher.sourcePsi?.text.orEmpty())
    }

    /**
     * [call] runs its block somewhere not known to be off the main thread, whatever is around it: a switch to the main
     * dispatcher, a post to a looper, or a `launch`/`async` on a scope named in front of it (a scope runs on its own
     * dispatcher; one on the block's own scope, with no receiver written, keeps the context around it).
     */
    private fun switchesElsewhere(call: UCallExpression): Boolean {
        val name = call.methodName ?: return false
        if (name in MAIN_POSTS) return true
        if (name !in SWITCHES) return false
        val dispatcher = call.valueArguments.firstOrNull { it !is ULambdaExpression }?.sourcePsi?.text.orEmpty()
        if (dispatcher.contains("Main")) return true
        if (name != "launch" && name != "async") return false
        val receiver = call.receiver ?: (unwrapped(call.uastParent) as? UQualifiedReferenceExpression)?.receiver
        return receiver != null && receiver.sourcePsi?.text?.trim() != "this"
    }

    /**
     * [lambda] is given to a parameter of [call] marked `@OffMainOnly`: the function promises to run that block off the
     * main thread (as a store's `locked` runs its block on its own writer).
     */
    private fun toAnOffMainBlock(context: JavaContext, call: UCallExpression, lambda: ULambdaExpression): Boolean {
        val method = call.resolve() ?: return false
        val parameter = context.evaluator.computeArgumentMapping(call, method).entries
            .firstOrNull { (argument, _) -> argument == lambda || unwrappedDown(argument) == lambda }?.value ?: return false
        return marked(parameter)
    }

    private fun unwrappedDown(element: UElement): UElement {
        var at = element
        while (at is UParenthesizedExpression) at = at.expression
        return at
    }

    /** [call] is an operator of a flow chain that later goes through `flowOn` with a background dispatcher. */
    private fun inFlowEndingOffMain(call: UCallExpression): Boolean {
        var chain: UElement? = unwrapped(call.uastParent)
        while (chain is UQualifiedReferenceExpression) {
            val selector = chain.selector as? UCallExpression
            if (selector != null && selector.methodName == "flowOn") {
                val dispatcher = selector.valueArguments.firstOrNull()?.sourcePsi?.text.orEmpty()
                if (backgroundDispatcher(dispatcher)) return true
            }
            chain = unwrapped(chain.uastParent)
        }
        return false
    }

    /** [element] past any parentheses around it. */
    private fun unwrapped(element: UElement?): UElement? {
        var at = element
        while (at is UParenthesizedExpression) at = at.uastParent
        return at
    }

    private fun backgroundDispatcher(written: String): Boolean = written.filterNot { it.isWhitespace() }.let { text ->
        text.isNotBlank() && !text.contains("Main") && !text.contains("EmptyCoroutineContext") && BACKGROUND.any { text.contains(it) }
    }

    companion object {
        const val MARK = "com.valoser.futacha.shared.util.OffMainOnly"
        private val SWITCHES = setOf("withContext", "runInterruptible", "launch", "async")
        /** Calls whose block runs on a looper's thread (the main one, as the screens use them). */
        private val MAIN_POSTS = setOf("runOnUiThread", "post", "postDelayed", "postAtFrontOfQueue", "postOnAnimation")
        /** What names a background dispatcher: the IO and Default pools and the app's own (AppDispatchers.parsing...). */
        private val BACKGROUND = listOf("Dispatchers.IO", "Dispatchers.Default", "AppDispatchers.", "ioDispatcher", "backgroundDispatcher")

        val ISSUE: Issue = Issue.create(
            id = "OffMainOnlyCall",
            briefDescription = "Heavy work called where it may run on the main thread",
            explanation = """
                A function marked @OffMainOnly does heavy work synchronously (a whole stored list decoded or measured, \
                a file written or deleted, a disk cache opened). Called from a composable, an effect, a screen's scope \
                or a suspend function that does not switch, it runs on the main thread and the screen stops. Call it \
                inside withContext, runInterruptible, launch or async with a background dispatcher, inside a flow chain \
                that ends in flowOn with one, or inside another @OffMainOnly function.
            """,
            category = Category.PERFORMANCE,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(OffMainOnlyCallDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
