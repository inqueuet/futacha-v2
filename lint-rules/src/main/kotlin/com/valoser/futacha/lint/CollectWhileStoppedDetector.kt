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
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UMethod

/**
 * A flow collected by a screen's effect (`LaunchedEffect`, `produceState`) is collected only while the screen is
 * started: in the background every change of a store (a patrol, a watch sync, a download's progress, another mode's
 * write) still ran the screen's work with nothing on screen. Allowed:
 *
 * - a flow that starts at `snapshotFlow`, at an interaction source or at the screen's own channel (`receiveAsFlow`): the
 *   screen's own state, which changes only while it is used;
 * - a collection gated by the lifecycle: `flowWithLifecycle(…)` in its chain, or inside `repeatOnLifecycle { }`;
 *
 * Read in order: the screen's source or the gate counts only when every step after it keeps to that one flow (a map, a
 * filter, a debounce). A step that brings in another flow (`combine`, `flatMapLatest`, `merge`) runs that flow's
 * changes too, so a source or a gate before it no longer covers them. Until 2026-12-21 any of these words anywhere in
 * the chain's text (a lambda's body, a variable's name, a step before a `combine`) let the collection through.
 * - one that must go on in the background too (the app lock stopping a reading, two stores kept in agreement, an event
 *   stream that must not miss what comes while stopped), written with `@Suppress("CollectWhileStopped")` and why.
 */
class CollectWhileStoppedDetector : Detector(), SourceCodeScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(UCallExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitCallExpression(node: UCallExpression) {
            if (node.methodName !in COLLECTS) return
            if (!inScreenEffect(node)) return
            val steps = stepsOf(node)
            if (coveredBy(steps, ::screenSource) || coveredBy(steps) { step, _ -> step.call && step.name in GATES }) return
            if (insideRepeatOnLifecycle(node)) return
            context.report(
                ISSUE, node, context.getCallLocation(node, includeReceiver = false, includeArguments = false),
                "A screen's effect collects this flow also while the app is in the background: gate it " +
                    "(`flowWithLifecycle(lifecycle)`), or write `@Suppress(\"CollectWhileStopped\")` with why it must go on",
            )
        }
    }

    /**
     * The steps of [node]'s receiver chain in order, from where it starts to the one before the collect: `a.b().c?.collect`
     * gives a, b, c (a safe call is a step as a plain one is).
     */
    private fun stepsOf(node: UCallExpression): List<Step> {
        val call = node.sourcePsi as? KtCallExpression ?: return emptyList()
        var receiver: KtExpression? = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call }?.receiverExpression
        val steps = ArrayDeque<Step>()
        while (receiver != null) {
            receiver = when (val at = KtPsiUtil.safeDeparenthesize(receiver)) {
                is KtQualifiedExpression -> { steps.addFirst(stepName(at.selectorExpression)); at.receiverExpression }
                else -> { steps.addFirst(stepName(at)); null }
            }
        }
        return steps.toList()
    }

    /** One step of a chain: its name, and whether it is a call (`snapshotFlow { }`) or a value read (`interactions`). */
    private data class Step(val name: String, val call: Boolean)

    private fun stepName(step: KtExpression?): Step = when (step) {
        is KtCallExpression -> Step(step.calleeExpression?.text.orEmpty(), call = true)
        is KtNameReferenceExpression -> Step(step.getReferencedName(), call = false)
        else -> Step("", call = false)
    }

    /** The last step that [counts] is followed only by steps that keep to its one flow. */
    private fun coveredBy(steps: List<Step>, counts: (step: Step, at: Int) -> Boolean): Boolean {
        val at = steps.indices.lastOrNull { counts(steps[it], it) } ?: return false
        return steps.drop(at + 1).all { it.call && it.name in KEEPING_THE_FLOW }
    }

    /**
     * [step] at [at] starts the screen's own state: a call of `snapshotFlow` (written with its package or not), and
     * `interactions` or `receiveAsFlow()` read off something before them. A value of the screen merely named so is no
     * source.
     */
    private fun screenSource(step: Step, at: Int): Boolean = when (step.name) {
        "snapshotFlow" -> step.call
        "interactions" -> !step.call && at > 0
        "receiveAsFlow" -> step.call && at > 0
        else -> false
    }

    private fun inScreenEffect(node: UElement): Boolean = enclosingLambdaCalls(node).any { it in EFFECTS }

    private fun insideRepeatOnLifecycle(node: UElement): Boolean = enclosingLambdaCalls(node).any { it == "repeatOnLifecycle" }

    /** The names of the calls whose lambdas enclose [node], inside out, up to its function. */
    private fun enclosingLambdaCalls(node: UElement): List<String> {
        val names = mutableListOf<String>()
        var at: UElement? = node.uastParent
        while (at != null && at !is UMethod) {
            if (at is ULambdaExpression) {
                val call = at.uastParent as? UCallExpression ?: at.uastParent?.uastParent as? UCallExpression
                call?.methodName?.let(names::add)
            }
            at = at.uastParent
        }
        return names
    }

    companion object {
        private val COLLECTS = setOf("collect", "collectLatest", "collectIndexed")
        private val EFFECTS = setOf("LaunchedEffect", "produceState")
        private val GATES = setOf("flowWithLifecycle")
        /** Steps that change or thin out the one flow they are given and bring in no other. */
        private val KEEPING_THE_FLOW = setOf(
            "map", "mapNotNull", "mapLatest", "filter", "filterNot", "filterNotNull", "filterIsInstance",
            "distinctUntilChanged", "distinctUntilChangedBy", "onEach", "debounce", "sample", "conflate", "buffer",
            "drop", "dropWhile", "take", "takeWhile", "onStart", "onCompletion", "catch", "flowOn", "scan",
            "runningFold", "runningReduce", "withIndex", "cancellable",
        )

        val ISSUE: Issue = Issue.create(
            id = "CollectWhileStopped",
            briefDescription = "A screen's effect collects a flow while the app is in the background",
            explanation = """
                A `LaunchedEffect` or `produceState` keeps running while the app is in the background, so a flow it \
                collects keeps running the screen's work for every change. Gate it with `flowWithLifecycle`, or say \
                with a suppression why it must go on.
            """,
            category = Category.PERFORMANCE,
            priority = 6,
            severity = Severity.ERROR,
            implementation = Implementation(CollectWhileStoppedDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
