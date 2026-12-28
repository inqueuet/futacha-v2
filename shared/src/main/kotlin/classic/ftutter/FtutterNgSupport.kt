package com.valoser.futacha.shared.classic.ftutter

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import com.valoser.futacha.shared.util.ThreadWorkTime

/**
 * 照合する文字列を包み、1,024文字読むごとに期限と取り消しを見る。JVM（java.util.regex）も Kotlin/Native の正規表現も、
 * 照合の間は文字列を CharSequence として1文字ずつ読むので、期限を過ぎると [FtutterRegexTimeoutException] で照合が止まる
 * （`(a|aa)+$`のようなパターンでも固まらない）。
 */
internal class FtutterDeadlineCharSequence(
    private val text: CharSequence,
    private val deadline: TimeMark,
    private val ensureActive: () -> Unit = {},
    private val reads: IntArray = IntArray(1)
) : CharSequence {
    override val length: Int get() = text.length

    override fun get(index: Int): Char {
        val count = reads[0] + 1
        reads[0] = count
        if (count and FTUTTER_REGEX_CHECK_MASK == 0) {
            ensureActive()
            if (deadline.hasPassedNow()) throw FtutterRegexTimeoutException()
        }
        return text[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        FtutterDeadlineCharSequence(text.subSequence(startIndex, endIndex), deadline, ensureActive, reads)

    override fun toString(): String = text.toString()
}

/**
 * What one NG regular expression said about one text. [Undetermined] is not [NoMatch]: the rule ran out of its time, the
 * pattern is too slow to use, or the text is longer than the part a match may read. Folding it into "no match" let a cut
 * text's end pass for the post's end (`…$` hid a post that went on), and a rule that ran out of time read as "not there".
 */
internal enum class NgRegexVerdict { Match, NoMatch, Undetermined }

/**
 * Whether a screen that hides by an NG rule, or picks out by a watch word, takes the text: a match only. An undetermined
 * text is shown as it is, neither hidden nor picked out: hiding it would hide every long post and every post after a
 * rule ran out of time, whatever it says, while any regular-expression rule is on. The rules that ran out of time are
 * told apart (ふたったー風 names them: slowRules), so the person knows which ones are not working.
 */
internal fun NgRegexVerdict.takes(): Boolean = when (this) {
    NgRegexVerdict.Match -> true
    NgRegexVerdict.NoMatch -> false
    NgRegexVerdict.Undetermined -> false
}

/** 1回の照合（1つのレス・題名）に使える時間。普通の正規表現は数マイクロ秒で終わる。 */
internal val FTUTTER_NG_REGEX_MATCH_LIMIT: Duration = 200.milliseconds

/**
 * 登録の時の試し：パターンに出てくる文字（と英字・数字・空白・かな）を並べ、最後に当たらない文字を置いた文字列で、
 * 長さを少しずつ伸ばしながら照合してみる。1回が[stepLimit]を超えたら「時間がかかりすぎる」とする。
 *
 * 2026-10-15の再監査H1：以前は1回の照合を[FtutterDeadlineCharSequence]の期限で止める前提だったが、Androidの正規表現は
 * 入力を`String`にしてネイティブ（ICU）へ渡すので、照合の途中で期限を見られず、破滅的なパターンでは止まらなかった。
 * 長さを少しずつ伸ばせば、遅くなり始めた所で気づき、次の1回もその何倍かで終わる（`(a|aa)+$`のような指数的なものは
 * 短い長さで見つかる）ので、どの環境でも途中で止める必要が無い。
 * JVM・iOSでは、期限の包みも合わせて使う。
 *
 * 時間は、このスレッドが働いた分だけを数える（[ThreadWorkTime]）。端末が忙しくて待たされた時間まで数えると、普通の
 * パターンまで「遅い」になり、アプリを終えるまで使われなかった。それでも1回だけ遅い事はあるので、[FTUTTER_NG_REGEX_STEP_TRIES]
 * 回とも遅い時だけ「時間がかかりすぎる」とする。
 */
internal fun ftutterRegexIsTooSlow(
    regex: Regex,
    pattern: String,
    stepLimit: Duration = FTUTTER_NG_REGEX_STEP_LIMIT,
    /** The input as the engine sees it; the test passes the plain string to act like Android (no deadline checks). */
    input: (String, TimeMark) -> CharSequence = { probe, deadline -> FtutterDeadlineCharSequence(probe, deadline) },
    /** The probe lengths; としあき(仮) probes long texts further ([classicRegexIsSafeForLongText]). */
    lengths: List<Int> = FTUTTER_NG_REGEX_PROBE_LENGTHS,
    /** The time one probe of this length may take. */
    stepLimitFor: (Int) -> Duration = { stepLimit },
    timeSource: TimeSource = ThreadWorkTime
): Boolean {
    // ICU copies the input to native String storage, so neither coroutine cancellation
    // nor DeadlineCharSequence can stop a bad match. Reject this structural family
    // before giving even a short probe to that engine.
    if (ftutterRegexHasAmbiguousNestedRepetition(pattern)) return true
    // Symbols written in the pattern too (M77): a probe of letters alone never exercises `！`-only runs.
    val symbols = pattern.filter { !it.isLetterOrDigit() && !it.isWhitespace() && !it.isSurrogate() && it.code >= 0x20 }
        .toList().distinct().take(8)
    val literals = (pattern.filter { it.isLetterOrDigit() }.toList().distinct().take(8) + symbols + listOf('a', '1', ' ', 'あ', '.')).distinct()
    val units = literals.map { it.toString() } + literals.joinToString("")
    return units.any { unit ->
        lengths.any { length ->
            val probe = unit.repeat((length / unit.length).coerceAtLeast(1)) + "\u0001"
            val limit = stepLimitFor(length)
            (1..FTUTTER_NG_REGEX_STEP_TRIES).all {
                val started = timeSource.markNow()
                try {
                    val _ = regex.containsMatchIn(input(probe, started + limit * 4))
                    started.elapsedNow() > limit
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // 時間切れのほか、照合の中の深い再帰（JVM の StackOverflowError など）も使えないパターンとして扱う。
                    true
                }
            }
        }
    }
}

/** 試しの1回に使える時間。普通の正規表現は数マイクロ秒で終わる。 */
internal val FTUTTER_NG_REGEX_STEP_LIMIT: Duration = 25.milliseconds

/** 試しの1つの長さを、遅かった時に試す回数。全部遅い時だけ、そのパターンを使わない。 */
internal const val FTUTTER_NG_REGEX_STEP_TRIES = 3

@OptIn(ExperimentalAtomicApi::class)
internal fun ftutterRegexIsSafe(pattern: String, regex: Regex): Boolean {
    ftutterRegexVerdicts.load()[pattern]?.let { return it }
    val safe = !ftutterRegexIsTooSlow(regex, pattern)
    while (true) {
        val current = ftutterRegexVerdicts.load()
        if (current.containsKey(pattern) || ftutterRegexVerdicts.compareAndSet(current, current + (pattern to safe))) break
    }
    if (!safe) ftutterMarkSlowNgPattern(pattern)
    return safe
}

@OptIn(ExperimentalAtomicApi::class)
internal fun ftutterIsSlowNgPattern(pattern: String): Boolean = pattern in slowFtutterNgPatterns.load()

@OptIn(ExperimentalAtomicApi::class)
internal fun ftutterMarkSlowNgPattern(pattern: String) {
    while (true) {
        val current = slowFtutterNgPatterns.load()
        if (pattern in current) return
        if (slowFtutterNgPatterns.compareAndSet(current, current + pattern)) return
    }
}

/** まとまりの時間の合計（予算）を使い切った回数。[FTUTTER_NG_REGEX_BUDGET_PASSES]回で、以後は使わない。 */
@OptIn(ExperimentalAtomicApi::class)
private val ftutterBudgetPasses = AtomicReference<Map<String, Int>>(emptyMap())

/**
 * [pattern] used up its time in one pass (one thread, one catalog). One very long thread says little about the rule, so it
 * is set aside for good only after [FTUTTER_NG_REGEX_BUDGET_PASSES] passes; until then only the rest of the pass is
 * undetermined.
 */
@OptIn(ExperimentalAtomicApi::class)
internal fun ftutterNgBudgetRanOut(pattern: String) {
    while (true) {
        val current = ftutterBudgetPasses.load()
        val passes = (current[pattern] ?: 0) + 1
        if (!ftutterBudgetPasses.compareAndSet(current, current + (pattern to passes))) continue
        if (passes >= FTUTTER_NG_REGEX_BUDGET_PASSES) ftutterMarkSlowNgPattern(pattern)
        return
    }
}

internal const val FTUTTER_NG_REGEX_BUDGET_PASSES = 3

/** NGの正規表現の照合が時間内に終わらなかった（破滅的なバックトラックなど）。 */
internal class FtutterRegexTimeoutException : RuntimeException("NGの正規表現の照合が時間内に終わりませんでした")

internal const val FTUTTER_REGEX_CHECK_MASK = 0x3FF

/**
 * 試しの長さ：短い所は細かく（指数的な遅さを早く見つける）、その先は1.5倍ずつ200文字ほどまで（3乗以上の遅さ）。
 * 普通のパターンでも2乗の遅さはある（`a+b`を`aaa…`に当てる）ので、それを断らないよう長くしすぎない（iOSの正規表現は
 * JVMより遅く、2,048文字では`a+b`も25msを超えた）。
 */
internal val FTUTTER_NG_REGEX_PROBE_LENGTHS: List<Int> =
    (2..40 step 2).toList() + generateSequence(60) { (it * 3) / 2 }.takeWhile { it <= 256 }.toList()

/**
 * パターンごとの試しの結果（アプリの起動中だけ覚える）。照合の前に必ず通す（H1：Androidでは照合を途中で止められない
 * ので、以前に保存された・取り込まれたルールも、使う前に試して遅いものは使わない）。重いので、メインスレッドの外で呼ぶ。
 */
@OptIn(ExperimentalAtomicApi::class)
internal val ftutterRegexVerdicts = AtomicReference<Map<String, Boolean>>(emptyMap())

/**
 * 照合が時間内に終わらなかったパターン（アプリの起動中だけ覚える）。以後の照合では使わず、NGの一覧に
 * 「照合に時間がかかるため使っていません」と出す。
 */
@OptIn(ExperimentalAtomicApi::class)
internal val slowFtutterNgPatterns = AtomicReference<Set<String>>(emptySet())
