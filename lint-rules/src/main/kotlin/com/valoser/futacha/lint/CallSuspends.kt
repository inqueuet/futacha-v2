package com.valoser.futacha.lint

import com.android.tools.lint.detector.api.JavaContext
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.uast.UCallExpression

/** Whether [node] calls a suspend function: of a library, of the app, or a local one (whose light method may not say so). */
internal fun callSuspends(context: JavaContext, node: UCallExpression): Boolean {
    val method = node.resolve()
    if (method != null && context.evaluator.isSuspend(method)) return true
    val declared = (method as? org.jetbrains.kotlin.asJava.elements.KtLightMethod)?.kotlinOrigin as? KtNamedFunction
        ?: (method?.navigationElement as? KtNamedFunction)
        ?: (node.sourcePsi as? KtCallExpression)?.calleeExpression?.references?.firstNotNullOfOrNull { it.resolve() as? KtNamedFunction }
        ?: return false
    return declared.hasModifier(KtTokens.SUSPEND_KEYWORD)
}
