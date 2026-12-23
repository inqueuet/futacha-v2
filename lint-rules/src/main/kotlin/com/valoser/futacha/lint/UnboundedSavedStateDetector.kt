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
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiType
import com.intellij.psi.PsiWildcardType
import com.intellij.psi.util.TypeConversionUtil
import org.jetbrains.uast.UCallExpression

/**
 * What `rememberSaveable` keeps goes into the Activity's saved state, which crosses Binder (1 MB for the process). A
 * value that can grow (a text, a list, anything made of them) is saved through a BoundedSaver (BoundedSavedState.kt),
 * which limits its saved form. A value with no saver is allowed only when it cannot grow: a primitive, its boxed form,
 * or an enum. A saver given is allowed only when its type is a BoundedSaver. A State's value is read through State<T>
 * itself, also for a State of its own with no type argument (`class Draft : MutableState<String>`), which was taken for
 * a primitive state and let through; a value whose type is not known is found, not let through. rememberTextFieldState
 * saves its whole text with no limit and takes no saver: it is always found.
 */
class UnboundedSavedStateDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("rememberSaveable", "rememberTextFieldState")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val owner = method.containingClass?.qualifiedName ?: return
        if (node.methodName == "rememberTextFieldState") {
            if (!owner.startsWith(TEXT_INPUT_PACKAGE)) return
            context.report(
                ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
                "`rememberTextFieldState` saves its whole text with no size limit and takes no saver: keep the text in " +
                    "`rememberSaveable(stateSaver = BoundedSavedText)` and the field in `remember { TextFieldState() }`",
            )
            return
        }
        if (!owner.startsWith(SAVEABLE_PACKAGE)) return
        val evaluator = context.evaluator
        val arguments = evaluator.computeArgumentMapping(node, method)
        val saver = arguments.entries.firstOrNull { (_, parameter) -> parameter.name in SAVER_PARAMETERS }?.key
        if (saver != null) {
            val saverClass = (saver.getExpressionType() as? PsiClassType)?.resolve()
            if (saverClass != null && evaluator.inheritsFrom(saverClass, BOUNDED_SAVER, false)) return
            context.report(
                ISSUE, saver, context.getLocation(saver),
                "This saver has no size limit: use a `BoundedSaver` (BoundedSavedText, BoundedSavedTextList, boundedListSaver)",
            )
            return
        }
        val saved = savedValueType(context, node.getExpressionType())
        if (saved != null && cannotGrow(context, saved)) return
        context.report(
            ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
            "`rememberSaveable` keeps a `${saved?.presentableText ?: "value of an unknown type"}` with no size limit in the saved state: give it a " +
                "`BoundedSaver` (`stateSaver = BoundedSavedText`, `BoundedSavedTextList`, or one from `boundedListSaver`)",
        )
    }

    /**
     * The value saved: a State's value as State<T> gives it (MutableIntState is a State<Int>; a State of its own with no
     * type argument gives the T it passes to State), or the remembered value itself. Null when it cannot be told.
     */
    private fun savedValueType(context: JavaContext, type: PsiType?): PsiType? {
        val classType = type as? PsiClassType ?: return type
        val resolved = classType.resolve() ?: return type
        if (!context.evaluator.inheritsFrom(resolved, STATE, false)) return type
        val state = context.evaluator.findClass(STATE) ?: return null
        val value = state.typeParameters.firstOrNull() ?: return null
        val held = TypeConversionUtil.getSuperClassSubstitutor(state, classType).substitute(value)
        return (held as? PsiWildcardType)?.bound ?: held
    }

    private fun cannotGrow(context: JavaContext, type: PsiType): Boolean {
        if (type is PsiPrimitiveType) return true
        val classType = type as? PsiClassType ?: return false
        if (classType.canonicalText.removeSuffix("?") in BOXED) return true
        val resolved = classType.resolve() ?: return false
        return resolved.isEnum
    }

    companion object {
        private const val SAVEABLE_PACKAGE = "androidx.compose.runtime.saveable"
        private const val TEXT_INPUT_PACKAGE = "androidx.compose.foundation.text.input"
        private const val BOUNDED_SAVER = "com.valoser.futacha.shared.util.BoundedSaver"
        private const val STATE = "androidx.compose.runtime.State"
        private val SAVER_PARAMETERS = setOf("saver", "stateSaver")
        private val BOXED = setOf(
            "java.lang.Boolean", "java.lang.Integer", "java.lang.Long", "java.lang.Float", "java.lang.Double",
            "java.lang.Short", "java.lang.Byte", "java.lang.Character",
        )

        val ISSUE: Issue = Issue.create(
            id = "UnboundedSavedState",
            briefDescription = "A saved value with no size limit",
            explanation = """
                rememberSaveable writes its value into the Activity's saved state, which crosses Binder, whose buffer \
                is 1 MB for the whole process: a long text or list saved there can fail the save \
                (TransactionTooLargeException). A value that can grow is saved through a BoundedSaver, which limits \
                its saved form and keeps a longer value in the process.
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(UnboundedSavedStateDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
