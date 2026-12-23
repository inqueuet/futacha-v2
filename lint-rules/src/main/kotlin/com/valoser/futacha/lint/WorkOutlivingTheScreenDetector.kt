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
 * In the screens' code (a file under a `ui` folder), a function marked `@OutlivesTheScreen`
 * (shared/src/main/kotlin/util/OutlivesTheScreen.kt) is called, or handed on as a reference, only on lasting work: in a
 * block given to a `launch` or `async` of `LastingWork` (or a helper called on `LastingWork.asScope`), in a block given
 * to a parameter marked `@OutlivesTheScreen`, or inside another function marked so. On a screen's scope, in an effect or
 * in a composable, the send or the save stops when the screen goes.
 *
 * The nearest launch decides: a block launched on another scope (`screen.launch { }`) inside a lasting block runs on
 * that scope and stops with it. Until 2026-12-21 the walk went on past it to the lasting block around it.
 */
class WorkOutlivingTheScreenDetector : Detector(), SourceCodeScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> =
        listOf(UCallExpression::class.java, UCallableReferenceExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitCallExpression(node: UCallExpression) {
            val method = node.resolve()
            val name = node.methodName ?: method?.name.orEmpty()
            when {
                // A marked function that gives back a function value builds the work and runs none of it: the value is
                // handed to a parameter marked so, and checked where it is called.
                method != null && marked(method) -> if (!buildsWork(method)) check(context, node, name)
                // A call through a function value a parameter marked so holds (a runner handed in as a dependency).
                markedHolder(node) != null -> check(context, node, markedHolder(node).orEmpty())
            }
        }

        override fun visitCallableReferenceExpression(node: UCallableReferenceExpression) {
            val method = node.resolve() as? PsiMethod ?: return
            if (!marked(method)) return
            // Handed to a parameter marked so (its default value, or an argument for it): the holder is checked where called.
            if (handedToAMarkedParameter(context, node)) return
            check(context, node, node.callableName)
        }
    }

    private fun buildsWork(method: PsiMethod): Boolean {
        val type = (method.returnType as? com.intellij.psi.PsiClassType)?.resolve()?.qualifiedName.orEmpty()
        return type.startsWith("kotlin.jvm.functions.Function") || type.startsWith("kotlin.Function")
    }

    /** The name of the marked parameter or property whose function value [node] calls, or null. */
    private fun markedHolder(node: UCallExpression): String? {
        val callee = (node.sourcePsi as? org.jetbrains.kotlin.psi.KtCallExpression)?.calleeExpression ?: return null
        val target = callee.references.firstNotNullOfOrNull { it.resolve() } ?: return null
        val annotated = target as? org.jetbrains.kotlin.psi.KtAnnotated ?: return null
        return (target as? org.jetbrains.kotlin.psi.KtNamedDeclaration)?.name?.takeIf {
            annotated.annotationEntries.any(::isMark)
        }
    }

    /** [entry] names the mark, by its own name or by an import alias of it. */
    private fun isMark(entry: org.jetbrains.kotlin.psi.KtAnnotationEntry): Boolean {
        val written = entry.shortName?.asString() ?: return false
        if (written == "OutlivesTheScreen") return true
        val file = entry.containingKtFile
        return file.importDirectives.any { it.aliasName == written && it.importedFqName?.asString() == MARK }
    }

    private fun handedToAMarkedParameter(context: JavaContext, node: UCallableReferenceExpression): Boolean {
        val parameter = node.sourcePsi?.parent as? org.jetbrains.kotlin.psi.KtParameter
        if (parameter != null && parameter.annotationEntries.any(::isMark)) return true
        val call = unwrapped(node.uastParent) as? UCallExpression ?: return false
        return toALastingBlock(context, call, node)
    }

    private fun check(context: JavaContext, node: UElement, name: String) {
        if (!context.file.path.replace('\\', '/').contains("/ui/")) return
        if (onLastingWork(context, node)) return
        context.report(
            ISSUE, node, context.getLocation(node),
            "`$name` is marked `@OutlivesTheScreen`: call it in a block given to `LastingWork.launch` (or `async`, or a " +
                "helper on `LastingWork.asScope`), a parameter marked `@OutlivesTheScreen`, or another function marked so",
        )
    }

    private fun marked(owner: PsiModifierListOwner): Boolean =
        owner.annotations.any { it.qualifiedName == MARK || it.qualifiedName?.endsWith(".OutlivesTheScreen") == true }

    /** Some enclosing block of [node] runs on lasting work. */
    private fun onLastingWork(context: JavaContext, node: UElement): Boolean {
        var at: UElement? = node.uastParent
        while (at != null) {
            when (at) {
                is UMethod -> return marked(at.javaPsi)
                is ULambdaExpression -> {
                    // A local function marked so (UAST shows a local function as a lambda).
                    if ((at.sourcePsi as? org.jetbrains.kotlin.psi.KtNamedFunction)?.annotationEntries?.any(::isMark) == true) return true
                    val call = unwrapped(at.uastParent) as? UCallExpression ?: unwrapped(unwrapped(at.uastParent)?.uastParent) as? UCallExpression
                    if (call != null && (launchedOnLastingWork(call) || toALastingBlock(context, call, at))) return true
                    if (call != null && launchedOnAnotherScope(call)) return false
                }
            }
            at = at.uastParent
        }
        return false
    }

    /** [call] launches on `LastingWork` itself, or is a helper called on `LastingWork.asScope`. */
    private fun launchedOnLastingWork(call: UCallExpression): Boolean {
        val owner = call.resolve()?.containingClass?.qualifiedName
        if (call.methodName in LAUNCHES && owner == LASTING_WORK) return true
        val receiver = call.receiver ?: (unwrapped(call.uastParent) as? UQualifiedReferenceExpression)?.receiver
        val written = receiver?.sourcePsi?.text?.filterNot { it.isWhitespace() }.orEmpty()
        return written.endsWith(".asScope") || written.endsWith(")asScope")
    }

    /**
     * [call] launches its block on a scope named in front of it that is not lasting work: the block lives as long as that
     * scope. One with no receiver written (or `this`) is on the block's own scope and keeps what is around it.
     */
    private fun launchedOnAnotherScope(call: UCallExpression): Boolean {
        if (call.methodName !in LAUNCHES) return false
        val receiver = call.receiver ?: (unwrapped(call.uastParent) as? UQualifiedReferenceExpression)?.receiver
        return receiver != null && receiver.sourcePsi?.text?.trim() != "this"
    }

    /** [lambda] is given to a parameter of [call] marked `@OutlivesTheScreen`: the function runs it on lasting work. */
    private fun toALastingBlock(context: JavaContext, call: UCallExpression, lambda: UElement): Boolean {
        val method = call.resolve() ?: return toALocalLastingBlock(call, lambda)
        val parameter = context.evaluator.computeArgumentMapping(call, method).entries
            .firstOrNull { (argument, _) -> argument == lambda || unwrappedDown(argument) == lambda }?.value ?: return false
        return marked(parameter)
    }

    /** [lambda] is given to a parameter marked so of a local function [call] calls (one UAST does not resolve). */
    private fun toALocalLastingBlock(call: UCallExpression, lambda: UElement): Boolean {
        val ktCall = call.sourcePsi as? org.jetbrains.kotlin.psi.KtCallExpression ?: return false
        val function = ktCall.calleeExpression?.references?.firstNotNullOfOrNull { it.resolve() }
            as? org.jetbrains.kotlin.psi.KtNamedFunction ?: return false
        val parameters = function.valueParameters
        val argumentPsi = unwrappedDown(lambda).sourcePsi ?: return false
        val argument = ktCall.valueArguments.firstOrNull { valueArgument ->
            val expression = valueArgument.getArgumentExpression()
            expression != null && (expression == argumentPsi || com.intellij.psi.util.PsiTreeUtil.isAncestor(expression, argumentPsi, false))
        } ?: return false
        val parameter = when {
            argument.getArgumentName() != null -> parameters.firstOrNull { it.name == argument.getArgumentName()?.asName?.asString() }
            argument is org.jetbrains.kotlin.psi.KtLambdaArgument -> parameters.lastOrNull()
            else -> parameters.getOrNull(ktCall.valueArguments.indexOf(argument))
        } ?: return false
        return parameter.annotationEntries.any(::isMark)
    }

    private fun unwrappedDown(element: UElement): UElement {
        var at = element
        while (at is UParenthesizedExpression) at = at.expression
        return at
    }

    private fun unwrapped(element: UElement?): UElement? {
        var at = element
        while (at is UParenthesizedExpression) at = at.uastParent
        return at
    }

    companion object {
        const val MARK = "com.valoser.futacha.shared.util.OutlivesTheScreen"
        private const val LASTING_WORK = "com.valoser.futacha.shared.ui.LastingWork"
        private val LAUNCHES = setOf("launch", "async", "launchAlwaysCleaning")

        val ISSUE: Issue = Issue.create(
            id = "WorkOutlivingTheScreen",
            briefDescription = "Work that must outlive its screen runs on the screen's scope",
            explanation = """
                A function marked @OutlivesTheScreen is a send, a save, a stored setting, a delete, an export or a \
                restore a person asked for. On a screen's scope, in an effect or in a composable it stops half way when \
                the screen, the dialog or the mode goes. In the screens' code call it in a block given to \
                LastingWork.launch or async (or a helper on LastingWork.asScope), in a block given to a parameter \
                marked @OutlivesTheScreen, or inside another function marked so.
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(WorkOutlivingTheScreenDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
