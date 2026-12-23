package com.valoser.futacha.lint

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiType
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.getParentOfType

/**
 * Something that must be closed is never the value of a wait (withContext, runInterruptible, withTimeout and the like):
 * the wait drops its block's finished value when its coroutine is cancelled or times out as the block returns, and
 * nothing closes it. It is opened through keepOpened instead (KeepOpened.kt), which closes it on every such ending.
 *
 * KeptOpeningsArchitectureTest finds the same by the text, for opens named open...() and the JDK's streams. This check
 * knows the type: it finds a value that is an AutoCloseable (a stream, a descriptor, a cursor, a database) whatever the
 * call that made it is named, also inside a wrapper (`Result<InputStream>`, `Pair<Cursor, Int>`, a list), and the
 * awaits of another coroutine's value (`Deferred.await`, `awaitAll`), which drop it on a cancel of the waiting caller
 * just the same. Only the real keepOpened (com.valoser.futacha.shared.util) exempts a wait: a function of that name
 * elsewhere does not.
 */
class OpenedValueOfAWaitDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = WAITS

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val owner = method.containingClass?.qualifiedName ?: return
        if (!owner.startsWith("kotlinx.coroutines.")) return
        // A Result is an inline class: its Java type is erased to Object, so a Kotlin call is also asked through Kotlin's
        // own types, which keep Result<InputStream>.
        if (!mustBeClosed(context, node.getExpressionType(), depth = 0) && !kotlinTypeMustBeClosed(node)) return
        if (insideKeepOpened(node)) return
        context.report(
            ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
            "`${node.methodName}` drops this value when it is cancelled as its block returns, and nothing closes it: " +
                "open it through `keepOpened` and `keep()` it",
        )
    }

    /** [type] is something to close, or holds one in its type arguments (a Result, a Pair, a list), a few levels deep. */
    private fun mustBeClosed(context: JavaContext, type: PsiType?, depth: Int): Boolean {
        val classType = type as? PsiClassType ?: return false
        val resolved = classType.resolve()
        if (resolved != null && context.evaluator.inheritsFrom(resolved, "java.lang.AutoCloseable", false)) return true
        return depth < MAX_WRAPPING && classType.parameters.any { mustBeClosed(context, unbounded(it), depth + 1) }
    }

    private fun kotlinTypeMustBeClosed(node: UCallExpression): Boolean {
        val expression = (node.sourcePsi as? KtElement)?.let { it as? KtExpression ?: it.parent as? KtExpression } ?: return false
        return analyze(expression) {
            val type = expression.expressionType ?: return@analyze false
            fun closeable(type: KaType, depth: Int): Boolean =
                type.isSubtypeOf(AUTO_CLOSEABLE) ||
                    (depth < MAX_WRAPPING && type is KaClassType &&
                        type.typeArguments.any { argument -> argument.type?.let { closeable(it, depth + 1) } == true })
            closeable(type, 0)
        }
    }

    private fun unbounded(type: PsiType): PsiType? = when (type) {
        is com.intellij.psi.PsiWildcardType -> type.bound
        else -> type
    }

    /** Inside keepOpened's opening the wait's value is the kept one, which keepOpened closes when it is dropped. */
    private fun insideKeepOpened(node: UCallExpression): Boolean {
        var parent = node.getParentOfType(UCallExpression::class.java, true)
        while (parent != null) {
            if (parent.methodName == "keepOpened" && parent.resolve()?.containingClass?.qualifiedName == KEEP_OPENED_FILE) return true
            parent = parent.getParentOfType(UCallExpression::class.java, true)
        }
        return false
    }

    companion object {
        /** The waits that drop their block's finished value on a cancel or a timeout. */
        val WAITS = listOf(
            "withContext", "runInterruptible", "withTimeout", "withTimeoutOrNull", "coroutineScope", "supervisorScope",
            "await", "awaitAll",
        )

        /** The file class of the real keepOpened (shared/src/main/kotlin/util/KeepOpened.kt). */
        const val KEEP_OPENED_FILE = "com.valoser.futacha.shared.util.KeepOpenedKt"

        private val AUTO_CLOSEABLE = ClassId.topLevel(FqName("java.lang.AutoCloseable"))

        /** How deep in type arguments a value to close is looked for (Result<Pair<InputStream, Int>> is 2). */
        private const val MAX_WRAPPING = 3

        val ISSUE: Issue = Issue.create(
            id = "OpenedValueOfAWait",
            briefDescription = "Something to close is the value of a wait",
            explanation = """
                A wait (withContext, runInterruptible, withTimeout, withTimeoutOrNull, coroutineScope, supervisorScope, \
                Deferred.await, awaitAll) drops the value its block returned when its coroutine is cancelled or times \
                out just as the block returns, or was cancelled already. A stream, descriptor, cursor or database \
                returned that way, alone or in a Result, a Pair or a list, is never closed. Open it through keepOpened \
                and keep() it the moment it exists.
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(OpenedValueOfAWaitDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
