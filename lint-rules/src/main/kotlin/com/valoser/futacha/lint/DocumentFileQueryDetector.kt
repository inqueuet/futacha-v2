package com.valoser.futacha.lint

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Location
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiMethod
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement

/**
 * `DocumentFile`'s questions about a document (is it there, its name, its type, its size, may it be written, its
 * children) catch every failure of the provider's query and answer as if the document were not there: false, null, 0 or
 * an empty list. A save then read an earlier file as missing and took the whole new hidden file's record for nothing to
 * finish (CLAUDE.md, the state after a failure 6: never decide a state by guessing). Ask the provider through a query
 * whose failure throws (AndroidFileSystem's `queryTreeDocument` and `listTreeChildren`), so "not there" is said only
 * by an answer that lists nothing.
 */
class DocumentFileQueryDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = QUERIES.toList()

    /** Kotlin's property form (`file.name`, `file.isDirectory`) comes here too, as a call of its getter. */
    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        if (ofDocumentFile(context, method)) {
            report(context, context.getCallLocation(node, includeReceiver = false, includeArguments = false), node, method.name)
        }
    }

    private fun ofDocumentFile(context: JavaContext, method: PsiMethod): Boolean =
        context.evaluator.isMemberInClass(method, DOCUMENT_FILE) ||
            context.evaluator.isMemberInSubClassOf(method, DOCUMENT_FILE, strict = true)

    private fun report(context: JavaContext, location: Location, node: UElement, name: String) =
        context.report(ISSUE, node, location, message(name))

    private fun message(name: String) =
        "`DocumentFile.$name` reads a failed provider query as \"not there\" (false, null, 0, empty): ask through a " +
            "query whose failure throws (`queryTreeDocument`, `listTreeChildren`)"

    companion object {
        private const val DOCUMENT_FILE = "androidx.documentfile.provider.DocumentFile"

        /** Every question DocumentFile answers from a provider query it guards with a catch-all. */
        private val QUERIES = setOf(
            "exists", "findFile", "listFiles", "isDirectory", "isFile", "isVirtual", "length", "lastModified", "getName",
            "getType", "canRead", "canWrite",
        )

        val ISSUE: Issue = Issue.create(
            id = "DocumentFileQuery",
            briefDescription = "A DocumentFile question that answers a failed query as \"not there\"",
            explanation = """
                DocumentFile catches every failure of the provider's query (a provider that died, a timeout, a lost \
                grant) and answers false, null, 0 or an empty list, the same as a document that is not there. Code that \
                acts on "not there" then removes, overwrites or forgets what is there. Ask the provider through a query \
                whose failure throws, and take "not there" only from an answer that lists nothing.
            """,
            category = Category.CORRECTNESS,
            priority = 8,
            severity = Severity.ERROR,
            implementation = Implementation(DocumentFileQueryDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
