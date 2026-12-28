package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.ThreadWorkTime
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.classic.ftutter.ngSearchRegexOrNull
import com.valoser.futacha.shared.classic.ftutter.FTUTTER_NG_REGEX_MATCH_LIMIT
import com.valoser.futacha.shared.classic.ftutter.FTUTTER_NG_REGEX_STEP_LIMIT
import com.valoser.futacha.shared.classic.ftutter.FtutterDeadlineCharSequence
import com.valoser.futacha.shared.classic.ftutter.NgRegexVerdict
import com.valoser.futacha.shared.classic.ftutter.takes
import com.valoser.futacha.shared.classic.ftutter.ftutterIsSlowNgPattern
import com.valoser.futacha.shared.classic.ftutter.ftutterMarkSlowNgPattern
import com.valoser.futacha.shared.classic.ftutter.ftutterRegexIsSafe
import com.valoser.futacha.shared.classic.ftutter.ftutterRegexIsTooSlow
import kotlin.coroutines.cancellation.CancellationException
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration

/**
 * 参考アプリ 18-20's regular-expression NG and watch words for としあき(仮).
 *
 * The pattern is used as written: no options, so full/half width and upper/lower case are
 * told apart ("正規表現では上の2つを区別します"), and it is searched for anywhere in the text.
 * A pattern that cannot be read is skipped; a pattern found to be slow (the same probe and
 * time limit as ふたったー風) is not used, so a bad rule never freezes the screen.
 */
const val CLASSIC_NG_REGEX_MAX_CHARS = 100
const val CLASSIC_NG_REGEX_INVALID_MESSAGE = "正規表現として解釈できません"
const val CLASSIC_NG_REGEX_LABEL = "正規表現"

/** 18-20 shows a regular-expression rule as 「［正規表現］語」. */
fun classicNgRuleDisplayWord(word: String, isRegex: Boolean): String =
    if (isRegex) "［正規表現］$word" else word

/** The compiled pattern, or null when it cannot be read. */
fun classicNgRegexOrNull(pattern: String): Regex? {
    if (pattern.isEmpty()) return null
    return try {
        Regex(pattern)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }
}

/** What the add/edit dialog says about [pattern]; null when it can be saved. */
fun classicNgRegexInputError(pattern: String): String? = when {
    pattern.length > CLASSIC_NG_REGEX_MAX_CHARS -> "正規表現は${CLASSIC_NG_REGEX_MAX_CHARS}文字までです"
    classicNgRegexOrNull(pattern) == null -> CLASSIC_NG_REGEX_INVALID_MESSAGE
    else -> null
}

/**
 * The longest part of a text a regular expression is matched against. A post longer than this is
 * matched on its beginning only: Android cannot stop a running match, so the pattern is probed up
 * to this length before it meets a long text ([classicRegexIsSafeForLongText]). A match there counts
 * only when the engine never reached the cut (`hitEnd`); otherwise the answer is undetermined.
 */
const val CLASSIC_NG_REGEX_MAX_TEXT_CHARS = 4096

/** Texts up to this length are covered by the shared short probe ([ftutterRegexIsSafe]). */
private const val CLASSIC_NG_REGEX_SHORT_PROBE_CHARS = 256

/** One regular-expression rule ready for matching. */
class ClassicNgRegexWord(val pattern: String, val regex: Regex) {
    override fun equals(other: Any?): Boolean = other is ClassicNgRegexWord && other.pattern == pattern
    override fun hashCode(): Int = pattern.hashCode()
    override fun toString(): String = "CompatNgRegexWord($pattern)"

    /** What the pattern says about [text]: found, not there, or undetermined (see [NgRegexVerdict]). */
    internal fun verdict(text: String): NgRegexVerdict = search(text, searched).first

    /** The same question without a `.*` at the ends, which makes a line be read again from every letter of it. */
    private val searched: Regex by lazy(LazyThreadSafetyMode.PUBLICATION) { ngSearchRegexOrNull(pattern) ?: regex }

    /** Whether a screen takes [text] by this rule: a match only ([NgRegexVerdict.takes]). */
    fun takes(text: String): Boolean = verdict(text).takes()

    /** The part of [text] the pattern found, or null when it is not there or undetermined. */
    fun find(text: String): String? = if (searched !== regex && !takes(text)) null else search(text, regex).second

    /** Runs the one-time probes now ([classicWarmNgRegexWords]). */
    internal fun warm() {
        if (ftutterRegexIsSafe(pattern, searched)) classicRegexIsSafeForLongText(pattern, searched)
    }

    private fun search(text: String, regex: Regex): Pair<NgRegexVerdict, String?> {
        val undetermined = NgRegexVerdict.Undetermined to null
        if (ftutterIsSlowNgPattern(pattern)) return undetermined
        // Android cannot stop a running match, so every pattern is probed once before use.
        if (!ftutterRegexIsSafe(pattern, searched)) return undetermined
        val cut = text.length > CLASSIC_NG_REGEX_MAX_TEXT_CHARS
        val target = if (cut) text.cutText(CLASSIC_NG_REGEX_MAX_TEXT_CHARS) else text
        if (target.length > CLASSIC_NG_REGEX_SHORT_PROBE_CHARS && !classicRegexIsSafeForLongText(pattern, searched)) return undetermined
        val started = ThreadWorkTime.markNow()
        return try {
            val matcher = regex.toPattern().matcher(FtutterDeadlineCharSequence(target, started + FTUTTER_NG_REGEX_MATCH_LIMIT))
            val found = matcher.find()
            // On a cut text, an answer holds for the whole post only when the engine never reached the cut: one that
            // did read the cut as the post's end (`…$`), or would have read on to a match past it.
            val answer = when {
                found && !(cut && matcher.hitEnd()) -> NgRegexVerdict.Match to matcher.group()
                !found && !cut -> NgRegexVerdict.NoMatch to null
                else -> undetermined
            }
            // A match that ran over the limit without being stopped (Android) is not tried again.
            if (started.elapsedNow() > FTUTTER_NG_REGEX_MATCH_LIMIT) ftutterMarkSlowNgPattern(pattern)
            answer
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            ftutterMarkSlowNgPattern(pattern)
            undetermined
        }
    }
}

/**
 * Probe lengths past the short probe, doubling up to [CLASSIC_NG_REGEX_MAX_TEXT_CHARS]. Each step may take
 * the short step's time scaled by the square of the length (an ordinary `a+b` is quadratic), but never
 * more than one match's limit, so a cubic or worse pattern is refused before it meets a long post.
 */
internal val CLASSIC_NG_REGEX_LONG_PROBE_LENGTHS: List<Int> =
    generateSequence(CLASSIC_NG_REGEX_SHORT_PROBE_CHARS * 2) { it * 2 }.takeWhile { it <= CLASSIC_NG_REGEX_MAX_TEXT_CHARS }.toList()

internal fun classicLongProbeStepLimit(length: Int): Duration {
    val scale = length.toDouble() / CLASSIC_NG_REGEX_SHORT_PROBE_CHARS
    return minOf(FTUTTER_NG_REGEX_STEP_LIMIT * (scale * scale), FTUTTER_NG_REGEX_MATCH_LIMIT)
}

@OptIn(ExperimentalAtomicApi::class)
private val classicLongTextVerdicts = AtomicReference<Map<String, Boolean>>(emptyMap())

/** Whether [pattern] stays fast on texts up to [CLASSIC_NG_REGEX_MAX_TEXT_CHARS] (probed once per pattern). */
@OptIn(ExperimentalAtomicApi::class)
internal fun classicRegexIsSafeForLongText(pattern: String, regex: Regex): Boolean {
    classicLongTextVerdicts.load()[pattern]?.let { return it }
    val safe = !ftutterRegexIsTooSlow(
        regex, pattern,
        lengths = CLASSIC_NG_REGEX_LONG_PROBE_LENGTHS,
        stepLimitFor = ::classicLongProbeStepLimit
    )
    while (true) {
        val current = classicLongTextVerdicts.load()
        if (current.containsKey(pattern) || classicLongTextVerdicts.compareAndSet(current, current + (pattern to safe))) break
    }
    if (!safe) ftutterMarkSlowNgPattern(pattern)
    return safe
}

private const val CLASSIC_NG_REGEX_CACHE_SIZE = 256

@OptIn(ExperimentalAtomicApi::class)
private val classicNgRegexCache = AtomicReference<Map<String, ClassicNgRegexWord?>>(emptyMap())

/** The compiled rule for [pattern], made once (a catalog asks for every cell), or null when it cannot be read. */
@OptIn(ExperimentalAtomicApi::class)
fun classicNgRegexWordOrNull(pattern: String): ClassicNgRegexWord? {
    val cached = classicNgRegexCache.load()
    if (cached.containsKey(pattern)) return cached[pattern]
    val word = classicNgRegexOrNull(pattern)?.let { ClassicNgRegexWord(pattern, it) }
    while (true) {
        val current = classicNgRegexCache.load()
        val next = (if (current.size >= CLASSIC_NG_REGEX_CACHE_SIZE) emptyMap() else current) + (pattern to word)
        if (classicNgRegexCache.compareAndSet(current, next)) break
    }
    return word
}

/** What a list of NG rules says under [rule] when it is not used, or null while it works. Off the main thread. */
fun classicNgRuleProblem(rule: ClassicNgRule): String? {
    if (!rule.isRegex) return null
    val word = classicNgRegexWordOrNull(rule.normalizedValue) ?: return CLASSIC_NG_REGEX_UNREADABLE_PROBLEM
    word.warm()
    return CLASSIC_NG_REGEX_SLOW_PROBLEM.takeIf { ftutterIsSlowNgPattern(word.pattern) }
}

const val CLASSIC_NG_REGEX_UNREADABLE_PROBLEM = "正規表現が正しくないため使っていません"
const val CLASSIC_NG_REGEX_SLOW_PROBLEM = "照合に時間がかかるため使っていません"

/** The regular-expression rules among [rules] that can be read, once per pattern. */
fun classicNgRegexWords(rules: Sequence<ClassicNgRule>): List<ClassicNgRegexWord> =
    rules.filter(ClassicNgRule::isRegex)
        .map(ClassicNgRule::normalizedValue)
        .distinct()
        .mapNotNull(::classicNgRegexWordOrNull)
        .toList()

/**
 * Runs the one-time probes of [words] now. Call it off the main thread before the words meet the
 * screen (a catalog cell asks for its watch words while it is drawn).
 */
fun classicWarmNgRegexWords(words: List<ClassicNgRegexWord>) {
    words.forEach(ClassicNgRegexWord::warm)
}
