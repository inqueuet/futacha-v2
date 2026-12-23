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
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.ULiteralExpression
import org.jetbrains.uast.ULocalVariable
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.visitor.AbstractUastVisitor
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.skipParenthesizedExprDown
import org.jetbrains.uast.toUElement

/**
 * A text is cut to a length only through the shared cut (cutText, cutTextMarked, cutTextEnd, takeCharacters in
 * TextCut.kt), which never splits a character; an id, a URL or a key is never cut at all, but refused whole. A raw
 * `take` or `takeLast` of a text, or a `substring(0, n)` whose end is not found in the text (a separator's index), split
 * an emoji or a letter with its mark, and cut ids and URLs sent to the watch (2026-12-15).
 */
class RawTextCutDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("take", "takeLast", "substring")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        if (context.file.name == DEFINED_IN) return
        val owner = method.containingClass?.qualifiedName ?: return
        val cut = when (method.name) {
            "take", "takeLast" -> owner.startsWith("kotlin.text.StringsKt")
            "substring" -> (owner == "java.lang.String" || owner.startsWith("kotlin.text.StringsKt")) && isPrefixToALength(node)
            else -> false
        }
        if (!cut) return
        context.report(
            // At the name of the call, so a finding says which call of a chain it is.
            ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = true),
            "Cut a text with `cutText` / `cutTextMarked` / `cutTextEnd` / `takeCharacters` (they never split a character); " +
                "an id, a URL or a key is refused whole, never cut",
        )
    }

    /** `substring(0, end)` where the end is not a position found in the text (indexOf and the like). */
    private fun isPrefixToALength(node: UCallExpression): Boolean {
        val arguments = node.valueArguments
        if (arguments.size != 2) return false
        // Only a written 0: a `var start = 0` moved along a text is a window, not a cut from the start.
        val start = arguments[0].skipParenthesizedExprDown() as? ULiteralExpression ?: return false
        if (start.value != 0) return false
        return !isFoundPosition(arguments[1], depth = 0)
    }

    /** The end is (or is made from) a position found in the text: an index search, or a local holding one. */
    private fun isFoundPosition(expression: UExpression, depth: Int): Boolean {
        val end = expression.skipParenthesizedExprDown()
        if (FOUND.containsMatchIn(end.sourcePsi?.text.orEmpty())) return true
        if (depth > 2) return false
        var found = false
        end.accept(object : AbstractUastVisitor() {
            override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                val variable = (node as UReferenceExpression).resolve()?.toUElement() as? ULocalVariable
                val initializer = variable?.uastInitializer
                if (initializer != null && isFoundPosition(initializer, depth + 1)) found = true
                return false
            }
        })
        return found
    }

    companion object {
        private const val DEFINED_IN = "TextCut.kt"
        private val FOUND = Regex("""\b(indexOf|lastIndexOf|indexOfFirst|indexOfLast|indexOfAny|lastIndexOfAny)\b|\.range\b""")

        val ISSUE: Issue = Issue.create(
            id = "RawTextCut",
            briefDescription = "A text is cut without the shared cut",
            explanation = """
                `take`, `takeLast` and `substring(0, n)` cut a text at a UTF-16 unit, which can split an emoji, a flag \
                or a letter with its mark into a broken character. Cut a text that may be shown shorter with cutText, \
                cutTextMarked, cutTextEnd or takeCharacters (TextCut.kt). An id, a URL or a key must not be cut at all: \
                refuse it whole instead.
            """,
            category = Category.CORRECTNESS,
            priority = 7,
            severity = Severity.ERROR,
            implementation = Implementation(RawTextCutDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
