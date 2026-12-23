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
import com.android.tools.lint.client.api.UElementHandler
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.toUElementOfType
import org.jetbrains.uast.visitor.AbstractUastVisitor

/**
 * An input field's change handler never cuts what was typed or pasted (CLAUDE.md, ownership and lifetime 5): an edit
 * past the field's limit is refused whole with `fieldEdit`, and only a search word, which may be lost, is cut with
 * `searchWordEdit`. The lock's password, the API key, the delete keys and the boards' addresses were cut to their
 * limits as they were typed, so a check made afterwards saw only the cut text: two passwords alike in their first 256
 * units were "the same", and a long address saved its start.
 *
 * A handler is a lambda passed for a parameter named `on…Change`, `on…Changed` or `on…Input` (`onValueChange`,
 * `onTextChange`, `onInput`), by name or by place.
 *
 * A cut is also found inside a function of this project the handler calls (two calls deep): ふたったー's delete-key
 * field called a normalizer that filtered and then cut to 8, and a check of the cut names in the handler saw nothing.
 * Only [searchWordEdit][ALLOWED] may be called for a cut.
 */
class CutFieldEditDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = CUTS

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        if (!inHandler(context, node)) return
        context.report(
            ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
            "An input field's edit is cut here: refuse an over-long edit whole with `fieldEdit(previous, edited, max)`; " +
                "only a search word may be cut, with `searchWordEdit`",
        )
    }

    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(UCallExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitCallExpression(node: UCallExpression) {
            val name = node.methodName ?: return
            if (name in CUTS || name in ALLOWED) return
            val method = node.resolve() ?: return
            if (!cutsInside(method, depth = 0)) return
            if (!inHandler(context, node)) return
            context.report(
                ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
                "An input field's edit is cut inside `$name`: refuse an over-long edit whole with " +
                    "`fieldEdit(previous, edited, max)`; only a search word may be cut, with `searchWordEdit`",
            )
        }
    }

    /** Every lambda around [node], out to its function: a cut inside `update { }`, `let { }` or `launch { }` counts. */
    private fun inHandler(context: JavaContext, node: UElement): Boolean =
        generateSequence(node.getParentOfType<ULambdaExpression>(ULambdaExpression::class.java, true)) {
            it.getParentOfType<ULambdaExpression>(ULambdaExpression::class.java, true)
        }.any { handler(context, it) }

    /** [method] is source of this project and cuts in its body, or in a function it calls (two calls deep). */
    private fun cutsInside(method: PsiMethod, depth: Int): Boolean {
        if (method.name in ALLOWED) return false
        val body = method.toUElementOfType<UMethod>()?.uastBody ?: return false
        var found = false
        body.accept(object : AbstractUastVisitor() {
            override fun visitCallExpression(node: UCallExpression): Boolean {
                if (found) return true
                val name = node.methodName
                if (name in CUTS) found = true
                else if (depth < 1 && name !in ALLOWED) node.resolve()?.let { if (it != method && cutsInside(it, depth + 1)) found = true }
                return super.visitCallExpression(node)
            }
        })
        return found
    }

    /** [lambda] is passed for a parameter named as a change handler ([HANDLER]), by name or by place. */
    private fun handler(context: JavaContext, lambda: ULambdaExpression): Boolean {
        val call = lambda.uastParent as? UCallExpression ?: return false
        val target = call.resolve() ?: return false
        val parameter = context.evaluator.computeArgumentMapping(call, target).entries
            .firstOrNull { (argument, _) -> argument == lambda || argument.sourcePsi == lambda.sourcePsi }?.value ?: return false
        return HANDLER.matches(parameter.name)
    }

    companion object {
        /** The cutting functions, and the frozen modes' names for the same cut. */
        private val CUTS = listOf("cutText", "cutTextMarked", "cutTextEnd", "takeCharacters")
        /** The one function that may be called for a cut: a search word may be lost. */
        private val ALLOWED = setOf("searchWordEdit")
        /**
         * The names a field's change handler goes by here: `on…Change`, `on…Changed`, and `on…Input` (futaber's NG word
         * row named its handler `onInput`, and a cut there passed when only `on…Change` was a handler).
         */
        private val HANDLER = Regex("""on\w*(?:Change|Changed|Input)""")

        @JvmField
        val ISSUE: Issue = Issue.create(
            id = "CutFieldEdit",
            briefDescription = "An input field's edit is cut to its limit",
            explanation = "A cut keeps the start of a pasted password, key or address, and the checks that follow see " +
                "something else than was typed. Refuse an edit past the limit whole (`fieldEdit`); cut only a search " +
                "word (`searchWordEdit`).",
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(CutFieldEditDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
