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
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.toUElement

/**
 * An effect (`LaunchedEffect`, `DisposableEffect`, `produceState`) keeps the values its block captured on the composition
 * it started in, until a key changes; what `remember` makes keeps them until a key changes too. A function read from that composition (a parameter of function type, a function or
 * a function value made in the composable) is that composition's: a callback registered by the effect, or a step run
 * after a suspension, called the first one after the screen had given newer ones (a volume key opened the thread of an
 * old list, a lock stopped a speaker already replaced while the new one read on).
 *
 * Read from the Kotlin syntax, each name found by the scopes around it (a lambda's own parameter, an earlier declaration
 * of an enclosing block, the composable's parameters), so the same name of something else does not count. In the block
 * of such an effect:
 *
 * - a function from the composable (its parameter of function type, a local function, a local value of function type,
 *   or a reference `::f` to a local function) read late (after a call of a suspend function, or in a lambda handed to a
 *   function that is not inline: a callback, a collector, the dispose step) is a key of the effect, or read through
 *   `rememberUpdatedState`; read at the start it is the starting composition's and current then;
 * - in a `DisposableEffect`, a callback it registers (a lambda inside its block) reads a plain value of the composable (a
 *   text, a number, a data class, an enum, a collection) only when it is a key (the callback outlives the start, which
 *   is when the block reads); a holder with an identity of its own (a scope, a list's state) is the same object later.
 *
 * A value delegated to anything (read through its holder at each read) or made by `remember…`, `mutableStateOf` or
 * `derivedStateOf` is current or kept on purpose and is not counted. A function made in the composable whose body
 * (with the local functions it calls) reads only such values and the effect's keys is not counted either. Where an old value is meant, write `@Suppress("StaleCaptureInEffect")` and why.
 */
class StaleCaptureInEffectDetector : Detector(), SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("LaunchedEffect", "DisposableEffect", "produceState", "remember")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val call = node.sourcePsi as? KtCallExpression ?: return
        val block = call.lambdaArguments.lastOrNull()?.getLambdaExpression()
            ?: call.valueArguments.lastOrNull()?.getArgumentExpression() as? KtLambdaExpression
            ?: return
        val composable = PsiTreeUtil.getParentOfType(call, KtNamedFunction::class.java)?.let(::outermost) ?: return
        val keys = call.valueArguments.filter { it !is KtLambdaArgument && it.getArgumentExpression() !== block }
            .flatMap { argument -> argument.getArgumentExpression()?.collectDescendantsOfType<KtNameReferenceExpression>().orEmpty() }
            .map { it.getReferencedName() }
            .toSet()
        val disposable = method.name == "DisposableEffect"
        val kept = method.name == "remember"
        val calls = block.collectDescendantsOfType<KtCallExpression>().map { it to (it.toUElement() as? UCallExpression)?.resolve() }
        // Where the block may be suspended (a call of a suspend function), and the lambdas that run later: every lambda
        // in the block but one handed to a function that runs it in place (inline, or a known one), so a callback, a
        // collector, the dispose step, or a lambda kept in a value or an object.
        val suspensions = calls.filter { (_, resolved) -> resolved != null && context.evaluator.isSuspend(resolved) }.map { it.first }
        val inPlaceCalls = calls.filter { (call, resolved) ->
            val name = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
            name in RUN_IN_PLACE || (resolved != null && context.evaluator.isInline(resolved))
        }.map { it.first }.toSet()
        val laterLambdas = block.collectDescendantsOfType<KtLambdaExpression>().filter { lambda ->
            lambda !== block && calledWith(lambda)?.let { it in inPlaceCalls } != true
        }.toSet()
        val told = HashSet<PsiElement>()
        for (reference in block.collectDescendantsOfType<KtNameReferenceExpression>()) {
            // `x.y`: only the leftmost name is read from the composable.
            if (!isRead(reference)) continue
            val name = reference.getReferencedName()
            if (name in keys) continue
            val target = resolve(reference) ?: continue
            if (target is KtLambdaExpression) continue
            if (block.isAncestor(target, strict = false)) continue
            if (!composable.isAncestor(target, strict = true)) continue
            val kind = kindOf(target, composable) ?: continue
            if (kept(target)) continue
            val function = kind == Kind.LocalFunction || isFunctionValue(target, reference)
            // A function handed on as a value (registered, stored, given to an object) is called later, except by a
            // function that runs it in place: counted where the block keeps or registers what it makes (`remember`, a
            // `DisposableEffect`); a `LaunchedEffect` hands it on to work that runs then, and later only after a wait.
            val inCallback = laterLambdas.any { it.isAncestor(reference, strict = true) } ||
                ((kept || disposable) && function && handedOn(reference, inPlaceCalls))
            // Read at the start (before any suspension and not in a callback), the value is the starting composition's
            // and current then.
            val late = inCallback || suspensions.any { suspension ->
                suspension.textRange.endOffset <= reference.textRange.startOffset &&
                    !suspension.isAncestor(reference, strict = true) && !inOtherBranch(suspension, reference)
            }
            if (!late) continue
            if (!function && !(disposable && inCallback && isPlainValue(context, reference))) continue
            // What `remember` keeps is made once: only a function it keeps for later (in a lambda, a value or an object)
            // is an old one; one called while it is made is current then.
            if (kept && !inCallback) continue
            // A function made in the composable is the starting composition's only through what it reads: one that reads
            // only current values (states, remembered holders, the effect's keys) is the same as a newer one.
            if (function && madeHere(target) && !readsOld(target, keys, composable, HashSet())) continue
            if (!told.add(target)) continue
            val message = if (kept) {
                "`remember` keeps `$name` of the composition it was made in: make it a key, or read it through " +
                    "`rememberUpdatedState` (`val latest by rememberUpdatedState(…)`)"
            } else if (function) {
                "`$name` is the function of the composition this effect started in: make it a key, or read it through " +
                    "`rememberUpdatedState` (`val latest by rememberUpdatedState(…)`)"
            } else {
                "The callback this effect registers reads `$name` as it was when the effect started: make it a key, or " +
                    "read it through `rememberUpdatedState`"
            }
            context.report(ISSUE, reference, context.getLocation(reference), message)
        }
    }

    private enum class Kind { Parameter, LocalValue, LocalFunction }

    /** The call [lambda] is an argument of, if it is one. */
    private fun calledWith(lambda: KtLambdaExpression): KtCallExpression? {
        var parent = lambda.parent
        if (parent is KtLabeledExpression) parent = parent.parent
        if (parent is KtLambdaArgument || parent is KtValueArgument) {
            var up = parent.parent
            if (up is KtValueArgumentList) up = up.parent
            return up as? KtCallExpression
        }
        return null
    }

    /**
     * Whether [reference], a function, is handed on as a value rather than called: given as an argument to a function
     * that does not run it in place, kept in a value, assigned, or returned.
     */
    private fun handedOn(reference: KtNameReferenceExpression, inPlaceCalls: Set<KtCallExpression>): Boolean {
        var element: PsiElement = reference
        var parent = element.parent
        while (parent is KtParenthesizedExpression) { element = parent; parent = parent.parent }
        return when (parent) {
            is KtValueArgument -> {
                var up = parent.parent
                if (up is KtValueArgumentList) up = up.parent
                up !is KtCallExpression || up !in inPlaceCalls
            }
            is KtProperty -> parent.initializer === element
            is KtBinaryExpression -> parent.operationToken == KtTokens.EQ && parent.right === element
            is KtReturnExpression -> true
            else -> false
        }
    }

    /**
     * Whether [reference] reads a name of its own: not the member after a dot (`x.y`, `x.close()`), nor the name of a
     * named argument (`f(index = …)`).
     */
    private fun isRead(reference: KtNameReferenceExpression): Boolean {
        val parent = reference.parent
        if (parent is KtQualifiedExpression && parent.selectorExpression === reference) return false
        if (parent is KtCallExpression && parent.calleeExpression === reference) {
            val outer = parent.parent
            if (outer is KtQualifiedExpression && outer.selectorExpression === parent) return false
        }
        return parent !is KtValueArgumentName
    }

    /** A local function, or a local value made of a lambda or a reference: its body is in the composable. */
    private fun madeHere(target: PsiElement): Boolean = when (target) {
        is KtNamedFunction -> target.isLocal
        is KtProperty -> target.isLocal && target.initializer?.let { KtPsiUtil.safeDeparenthesize(it) }
            .let { it is KtLambdaExpression || it is KtCallableReferenceExpression }
        else -> false
    }

    /**
     * Whether the body of [function] (a local function or lambda value), or of a local function it reads, reads a value of
     * the composition it was made in: a parameter or a local value of the composable that is neither kept current nor
     * one of the effect's [keys].
     */
    private fun readsOld(function: PsiElement, keys: Set<String>, composable: KtNamedFunction, seen: MutableSet<PsiElement>): Boolean {
        if (!seen.add(function)) return false
        val body = when (function) {
            is KtNamedFunction -> function
            is KtProperty -> function.initializer ?: return true
            else -> return true
        }
        for (reference in body.collectDescendantsOfType<KtNameReferenceExpression>()) {
            if (!isRead(reference)) continue
            if (reference.getReferencedName() in keys) continue
            val target = resolve(reference) ?: continue
            if (target is KtLambdaExpression) continue
            if (body.isAncestor(target, strict = false)) continue
            if (!composable.isAncestor(target, strict = true)) continue
            kindOf(target, composable) ?: continue
            if (kept(target)) continue
            if (madeHere(target)) {
                if (readsOld(target, keys, composable, seen)) return true
            } else {
                return true
            }
        }
        return false
    }

    /** The composable a local function or lambda sits in: the outermost named function. */
    private fun outermost(function: KtNamedFunction): KtNamedFunction {
        var current = function
        while (true) {
            current = PsiTreeUtil.getParentOfType(current, KtNamedFunction::class.java) ?: return current
        }
    }

    /**
     * The declaration [reference] names, found by the scopes around it: a parameter of a lambda or function in between,
     * then the declarations before it in each enclosing block, then the parameters of the composable. A name declared in
     * none of them is a member or a top-level name, not the composable's.
     */
    private fun resolve(reference: KtNameReferenceExpression): PsiElement? {
        val name = reference.getReferencedName()
        var child: PsiElement = reference
        var current: PsiElement? = reference.parent
        while (current != null) {
            when (current) {
                is KtLambdaExpression -> {
                    val parameters = current.valueParameters
                    if (parameters.isEmpty() && name == "it") return current
                    parameters.firstOrNull { it.name == name }?.let { return it }
                    parameters.flatMap { it.destructuringDeclaration?.entries.orEmpty() }.firstOrNull { it.name == name }?.let { return it }
                }
                is KtBlockExpression -> {
                    for (statement in current.statements) {
                        if (statement === child || statement.isAncestor(child, strict = false)) break
                        when (statement) {
                            is KtProperty -> if (statement.name == name) return statement
                            is KtNamedFunction -> if (statement.name == name) return statement
                            is KtDestructuringDeclaration -> statement.entries.firstOrNull { it.name == name }?.let { return it }
                            else -> Unit
                        }
                    }
                    // A local function can be called before it is written only in its own block; Kotlin refuses that, so
                    // only earlier statements count.
                }
                is KtNamedFunction -> {
                    current.valueParameters.firstOrNull { it.name == name }?.let { return it }
                    if (current.isLocal.not()) return null
                }
                is KtForExpression -> if (current.loopParameter?.name == name) return current.loopParameter
                is KtCatchClause -> if (current.catchParameter?.name == name) return current.catchParameter
            }
            child = current
            current = current.parent
        }
        return null
    }

    private fun kindOf(target: PsiElement, composable: KtNamedFunction): Kind? = when (target) {
        is KtParameter -> when {
            // A parameter of the composable itself, or of a lambda around the effect (its value is that call's).
            target.ownerFunction === composable -> Kind.Parameter
            target.parent?.parent is KtFunctionLiteral -> Kind.LocalValue
            else -> null
        }
        is KtProperty -> if (target.isLocal) Kind.LocalValue else null
        is KtDestructuringDeclarationEntry -> Kind.LocalValue
        is KtNamedFunction -> if (target.isLocal) Kind.LocalFunction else null
        else -> null
    }

    /** Made current or kept on purpose: `by rememberUpdatedState(…)`, `= remember { … }`, a state. */
    private fun kept(target: PsiElement): Boolean {
        val property = target as? KtProperty ?: return false
        // A delegated value is read through its holder at each read (`val x by someState`): never one of the past.
        if (property.delegateExpression != null) return true
        val made = (property.delegateExpression ?: property.initializer)?.let { KtPsiUtil.safeDeparenthesize(it) }?.let { expression ->
            ((expression as? KtCallExpression) ?: (expression as? KtQualifiedExpression)?.selectorExpression as? KtCallExpression)
                ?.calleeExpression?.text
        } ?: return false
        return made.startsWith("remember") || made == "mutableStateOf" || made == "mutableIntStateOf" ||
            made == "mutableLongStateOf" || made == "mutableFloatStateOf" || made == "derivedStateOf" || made == "mutableStateListOf" ||
            made == "mutableStateMapOf"
    }

    private fun isFunctionValue(target: PsiElement, reference: KtNameReferenceExpression): Boolean {
        val written = when (target) {
            is KtParameter -> target.typeReference?.text
            is KtProperty -> target.typeReference?.text
            else -> null
        }
        if (written != null && "->" in written) return true
        if (target is KtProperty) {
            val initializer = target.initializer?.let { KtPsiUtil.safeDeparenthesize(it) }
            if (initializer is KtLambdaExpression || initializer is KtCallableReferenceExpression) return true
        }
        val type = (reference.toUElement() as? UExpression)?.getExpressionType()?.canonicalText ?: return false
        return type.startsWith("kotlin.jvm.functions.Function") || type.startsWith("kotlin.reflect.KFunction") ||
            type.startsWith("kotlin.Function")
    }

    /** [first] and [second] sit in different branches of one `when` or `if`: only one of them runs. */
    private fun inOtherBranch(first: PsiElement, second: PsiElement): Boolean {
        val common = PsiTreeUtil.findCommonParent(first, second) ?: return false
        return when (common) {
            is KtWhenExpression -> common.entries.none { it.isAncestor(first, false) && it.isAncestor(second, false) } &&
                common.entries.any { it.isAncestor(first, false) } && common.entries.any { it.isAncestor(second, false) }
            is KtIfExpression -> {
                val then = common.then
                val other = common.`else`
                then != null && other != null &&
                    ((then.isAncestor(first, false) && other.isAncestor(second, false)) ||
                        (other.isAncestor(first, false) && then.isAncestor(second, false)))
            }
            else -> false
        }
    }

    /**
     * A value that a newer composition gives anew: a text, a number, a truth value, a data class, an enum or a collection.
     * A holder with an identity of its own (a scope, a list's state, a bus, a file system) is the same object in the
     * next composition and is not counted.
     */
    private fun isPlainValue(context: JavaContext, reference: KtNameReferenceExpression): Boolean {
        val type = (reference.toUElement() as? UExpression)?.getExpressionType() ?: return false
        if (type is PsiPrimitiveType) return true
        val text = type.canonicalText
        if (text in PLAIN_TYPES) return true
        val resolved = (type as? PsiClassType)?.resolve() ?: return false
        if (resolved.isEnum) return true
        if (context.evaluator.inheritsFrom(resolved, "java.util.Collection", false) ||
            context.evaluator.inheritsFrom(resolved, "java.util.Map", false)) return true
        val origin = (resolved as? KtLightClass)?.kotlinOrigin as? KtClass
        return origin?.isData() == true
    }

    companion object {
        /**
         * Functions that run their lambda in place, before they return (inline ones of the standard library and of the
         * project, which compiled classes do not always show as inline).
         */
        private val RUN_IN_PLACE = setOf(
            "let", "run", "also", "apply", "with", "takeIf", "takeUnless", "repeat", "forEach", "forEachIndexed",
            "map", "mapNotNull", "mapIndexed", "filter", "filterNot", "any", "all", "none", "first", "firstOrNull",
            "last", "lastOrNull", "find", "count", "sumOf", "fold", "onSuccess", "onFailure", "getOrElse", "recover",
            "use", "withLock", "synchronized", "runCatching", "buildList", "buildString", "buildMap", "ifEmpty",
            "ifBlank", "sortedBy", "groupBy", "associate", "associateBy", "flatMap", "partition", "minByOrNull",
            "maxByOrNull", "runSuspendCatchingPreservingCancellation", "runSuspendCatching", "indexOfFirst",
            "indexOfLast", "maxOf", "minOf", "maxOfOrNull", "minOfOrNull", "mapTo", "mapNotNullTo", "filterTo",
            "filterIndexed", "filterNotTo", "takeWhile", "dropWhile", "takeLastWhile", "dropLastWhile", "associateWith",
            "groupByTo", "flatMapTo", "onEach", "onEachIndexed", "single", "singleOrNull", "firstNotNullOf",
            "firstNotNullOfOrNull", "distinctBy", "sortedByDescending", "sortedWith", "sortBy", "sortByDescending",
            "joinToString", "getOrPut", "removeAll", "retainAll", "removeIf", "buildSet", "require", "check",
            "requireNotNull", "checkNotNull", "measureTimeMillis", "mapKeys", "mapValues", "filterKeys", "filterValues",
            "sumOfIndexed", "zip", "mapIndexedNotNull", "anyIndexed", "toSortedMap", "compareBy", "count",
        )

        private val PLAIN_TYPES = setOf(
            "java.lang.String", "java.lang.Integer", "java.lang.Long", "java.lang.Boolean", "java.lang.Float",
            "java.lang.Double", "java.lang.CharSequence",
        )

        val ISSUE: Issue = Issue.create(
            id = "StaleCaptureInEffect",
            briefDescription = "An effect, or what remember keeps, calls a function of an older composition",
            explanation = """
                An effect keeps what its block captured until a key changes. A function from the composable (a parameter \
                of function type, a local function or function value) read in the block is the starting composition's; \
                a callback it registers, or a step after a suspension, calls an old one. Make it a key, or read it \
                through rememberUpdatedState. In a DisposableEffect, a callback it registers reads a value of the \
                composable only as a key, or through rememberUpdatedState. What remember keeps (a lambda, an object \
                given a function) calls the function of the composition it was made in, until a key changes.
            """,
            category = Category.CORRECTNESS,
            priority = 7,
            severity = Severity.ERROR,
            implementation = Implementation(StaleCaptureInEffectDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
