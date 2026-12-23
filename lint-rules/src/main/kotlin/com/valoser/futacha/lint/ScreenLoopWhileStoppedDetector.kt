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
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.uast.UCallExpression

/**
 * An effect of a screen (`LaunchedEffect`, `produceState`) that repeats on a `delay` runs only while the screen is shown.
 * Read from the Kotlin syntax, so spaces, line breaks and a loop without braces do not change the answer. Each loop of
 * the block that has a `delay(…)` inside (`while`, `do … while`, `for`, with or without braces) is allowed when:
 *
 * - its own block calls `awaitShown()` as one of its statements, not inside an `if` or another branch, so every turn
 *   waits for the screen; or
 * - the block leaves first, before that loop, with `if (…) return@…` whose condition is true whenever a key of the effect
 *   named for being shown or in the foreground is false: `!shown`, or `!shown || …` (an `&&` is not: `!shown && enabled`
 *   keeps looping when enabled is false).
 *
 * WhileShownArchitectureTest finds the same by the text, as a second check. A wait for a deadline that must pass in the
 * background too is written with `@Suppress("ScreenLoopWhileStopped")` and the reason beside it.
 */
class ScreenLoopWhileStoppedDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("LaunchedEffect", "produceState")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val call = node.sourcePsi as? KtCallExpression ?: return
        val lambda = effectBlock(call) ?: return
        val keys = call.valueArguments.filter { it !is KtLambdaArgument }.mapNotNull { it.getArgumentExpression()?.text }
        val statements = lambda.bodyExpression?.statements.orEmpty()
        for (loop in lambda.collectDescendantsOfType<KtLoopExpression>()) {
            val body = loop.body ?: continue
            if (!waits(body)) continue
            if (eachTurnAwaitsShown(body)) continue
            if (leavesBeforeWhenNotShown(statements, loop, keys)) continue
            context.report(
                ISSUE, loop, context.getLocation(loop),
                "This loop waits with `delay` and keeps running while the screen is stopped: call `awaitShown()` as a " +
                    "statement of its block, or leave first with `if (!shown) return@…` on a key named for being shown",
            )
        }
    }

    private fun effectBlock(call: KtCallExpression): KtLambdaExpression? =
        call.lambdaArguments.lastOrNull()?.getLambdaExpression()
            ?: call.valueArguments.lastOrNull()?.getArgumentExpression() as? KtLambdaExpression

    /** A `delay(…)` anywhere in [body], also when it is the body itself (a loop without braces). */
    private fun waits(body: KtExpression): Boolean =
        // The search includes [body] itself, so a loop without braces whose body is the delay is found too.
        body.collectDescendantsOfType<KtCallExpression>().any { it.isNamed("delay") }

    /** One statement of the loop's own block is a call of `awaitShown()` (on a receiver or not). */
    private fun eachTurnAwaitsShown(body: KtExpression): Boolean {
        val statements = (bare(body) as? KtBlockExpression)?.statements ?: listOf(body)
        return statements.any { statement ->
            val bareStatement = bare(statement)
            val callee = (bareStatement as? KtQualifiedExpression)?.selectorExpression ?: bareStatement
            (bare(callee) as? KtCallExpression)?.isNamed("awaitShown") == true
        }
    }

    /** A statement of the effect's own block, before the one holding [loop], leaves whenever a shown key is false. */
    private fun leavesBeforeWhenNotShown(statements: List<KtExpression>, loop: KtLoopExpression, keys: List<String>): Boolean {
        for (statement in statements) {
            if (statement.isAncestor(loop, strict = false)) return false
            val (condition, then) = guardOf(bare(statement)) ?: continue
            if (!returns(then)) continue
            if (trueWhenAShownKeyIsFalse(condition, keys)) return true
        }
        return false
    }

    /** `if (c) x` with no else, or the same as `when { c -> x }` with one branch and no else: (c, x). */
    private fun guardOf(statement: KtExpression?): Pair<KtExpression?, KtExpression?>? = when (statement) {
        is KtIfExpression -> if (statement.`else` == null) statement.condition to statement.then else null
        is KtWhenExpression -> {
            val entry = statement.entries.singleOrNull()
            val condition = entry?.conditions?.singleOrNull() as? KtWhenConditionWithExpression
            if (statement.subjectExpression == null && entry != null && !entry.isElse && condition != null) {
                condition.expression to entry.expression
            } else {
                null
            }
        }
        else -> null
    }

    private fun returns(then: KtExpression?): Boolean = when (val inner = bare(then)) {
        is KtReturnExpression -> true
        is KtBlockExpression -> bare(inner.statements.singleOrNull()) is KtReturnExpression
        else -> false
    }

    /** `!shown`, or an `||` of conditions one of which is that; `&&` and anything else is not. */
    private fun trueWhenAShownKeyIsFalse(condition: KtExpression?, keys: List<String>): Boolean = when (condition) {
        is KtParenthesizedExpression -> trueWhenAShownKeyIsFalse(bare(condition), keys)
        is KtBinaryExpression -> condition.operationToken == KtTokens.OROR &&
            (trueWhenAShownKeyIsFalse(condition.left, keys) || trueWhenAShownKeyIsFalse(condition.right, keys))
        is KtPrefixExpression -> {
            val name = (bare(condition.baseExpression) as? KtNameReferenceExpression)?.getReferencedName()
            condition.operationToken == KtTokens.EXCL && name != null && SHOWN_NAME.containsMatchIn(name) &&
                keys.any { key -> Regex("""(?<![A-Za-z0-9_.])${Regex.escape(name)}(?![A-Za-z0-9_])""").containsMatchIn(key) }
        }
        else -> false
    }

    /** [expression] without the parentheses around it (Lint's tests also add them, and code may have them). */
    private fun bare(expression: KtExpression?): KtExpression? = expression?.let { KtPsiUtil.safeDeparenthesize(it) }

    private fun KtCallExpression.isNamed(name: String): Boolean = (calleeExpression as? KtNameReferenceExpression)?.getReferencedName() == name

    companion object {
        private val SHOWN_NAME = Regex("(?i)shown|foreground")

        val ISSUE: Issue = Issue.create(
            id = "ScreenLoopWhileStopped",
            briefDescription = "A screen's repeating effect runs while the screen is stopped",
            explanation = """
                A composition stays while the app is in the background, so a LaunchedEffect or produceState that loops \
                with delay keeps waking the app there. Each such loop calls awaitShown() as a statement of its own block, \
                or the effect leaves first with `if (!shown) return@…` (alone or in an ||) on a key named for being shown \
                or in the foreground. A condition with && does not stop it: `if (!shown && enabled) return` loops on when \
                enabled is false, and `if (enabled) awaitShown()` does not wait when enabled is false.
            """,
            category = Category.PERFORMANCE,
            priority = 7,
            severity = Severity.ERROR,
            implementation = Implementation(ScreenLoopWhileStoppedDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
