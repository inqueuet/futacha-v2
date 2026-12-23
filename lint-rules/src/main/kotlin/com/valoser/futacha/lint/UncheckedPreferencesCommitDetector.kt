package com.valoser.futacha.lint

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.ConstantEvaluator
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiMethod
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.uast.UCallExpression

/**
 * A SharedPreferences commit says whether the file reached the disk: its answer is read (CLAUDE.md, asynchronous 4). A
 * `commit()` whose value is dropped, and `edit(commit = …) { }` with anything but a written `false` (it returns nothing,
 * so its answer cannot be read at all; a value not known here is taken as a commit), are errors. A value given up on
 * purpose is written `val _ = editor.commit()` next to the reason. Only the part itself may commit: its file name and its
 * package both, since a file of the same name in another module or package is not the part.
 *
 * The watch-word notification id was used though its commit had failed: a process made again in the same second read
 * the earlier id and issued it again over the alert on screen.
 */
class UncheckedPreferencesCommitDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("commit", "edit")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val owner = method.containingClass?.qualifiedName ?: return
        if (node.methodName == "commit" && owner == EDITOR && !insideThePart(context)) {
            context.report(
                OUTSIDE_ITS_PART, node, context.getCallLocation(node, includeReceiver = false, includeArguments = true),
                "`commit()` outside `$PART`: use `commitEdits { }`, whose answer tells written from not written",
            )
        }
        when {
            node.methodName == "commit" && owner == EDITOR && dropped(node) -> context.report(
                ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = true),
                "The answer of `commit()` (whether the file reached the disk) is dropped: read it, or write `val _ =` with why",
            )
            node.methodName == "edit" && owner == KTX && mayCommit(context, node, method) -> context.report(
                ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = true),
                "`edit(commit = …)` returns nothing, so whether the file reached the disk is never known: write " +
                    "`commitEdits { }` and read its answer",
            )
        }
    }

    /** The part (PreferencesCommit.kt in its package), not any file of that name. */
    private fun insideThePart(context: JavaContext): Boolean =
        context.file.name == PART && context.uastFile?.packageName == PART_PACKAGE

    /** A commit argument other than a written `false`: true, or a value not known here (a variable, a call). */
    private fun mayCommit(context: JavaContext, node: UCallExpression, method: PsiMethod): Boolean =
        context.evaluator.computeArgumentMapping(node, method).any { (argument, parameter) ->
            parameter.name == "commit" && ConstantEvaluator.evaluate(null, argument) != false
        }

    /** Nobody reads the call's answer ([ValueUse], also inside a wrapper's lambda or as the last line of one giving Unit). */
    private fun dropped(node: UCallExpression): Boolean {
        val call = node.sourcePsi as? KtExpression ?: return false
        return ValueUse.dropped(call)
    }

    companion object {
        private const val EDITOR = "android.content.SharedPreferences.Editor"
        private const val KTX = "androidx.core.content.SharedPreferencesKt"
        private const val PART = "PreferencesCommit.kt"
        private const val PART_PACKAGE = "com.valoser.futacha.shared.util"

        /**
         * `Editor.commit()` is called only in PreferencesCommit.kt (core-wearable). Its Boolean folds "not written" into
         * one answer, while the memory may already show the new values: a watch read its snapshot back after a failed
         * commit and acknowledged it, and a mode switch read its journal back as gone and said it had undone nothing.
         * `commitEdits` answers Written or NotWritten, and says that no read proves a NotWritten write.
         */
        val OUTSIDE_ITS_PART: Issue = Issue.create(
            id = "PreferencesCommitOutsideItsPart",
            briefDescription = "SharedPreferences.Editor.commit() outside PreferencesCommit.kt",
            explanation = """
                A failed commit leaves the new values in SharedPreferences' memory while the disk keeps the earlier ones,                 so a read afterwards proves nothing. Write through commitEdits { } (PreferencesCommit.kt), which answers                 Written or NotWritten; after NotWritten write again or say not saved, never read back.
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(UncheckedPreferencesCommitDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )

        val ISSUE: Issue = Issue.create(
            id = "UncheckedPreferencesCommit",
            briefDescription = "A SharedPreferences commit whose answer is not read",
            explanation = """
                commit() answers whether the file reached the disk. Dropping the answer treats a write that failed as \
                kept, and edit(commit = true) cannot give the answer at all. Read it (check, a Result, a retry), or \
                write `val _ = editor.commit()` with the reason it may be given up.
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(UncheckedPreferencesCommitDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
