package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.normalizeCatalogSearchText
import com.valoser.futacha.shared.ui.board.thread.canonicalThreadSearchText
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import com.valoser.futacha.shared.classic.ftutter.FTUTTER_NG_REGEX_MATCH_LIMIT
import com.valoser.futacha.shared.classic.ftutter.FtutterDeadlineCharSequence
import com.valoser.futacha.shared.classic.ftutter.ftutterIsSlowNgPattern
import com.valoser.futacha.shared.classic.ftutter.ftutterMarkSlowNgPattern
import com.valoser.futacha.shared.classic.ftutter.ftutterNgBudgetRanOut
import com.valoser.futacha.shared.classic.ftutter.ngSearchRegexOrNull
import com.valoser.futacha.shared.classic.CLASSIC_NG_REGEX_SLOW_PROBLEM
import com.valoser.futacha.shared.classic.CLASSIC_NG_REGEX_UNREADABLE_PROBLEM
import com.valoser.futacha.shared.util.ThreadWorkTime
import com.valoser.futacha.shared.classic.ftutter.ftutterRegexIsSafe
import com.valoser.futacha.shared.classic.ftutter.NgRegexVerdict
import com.valoser.futacha.shared.classic.ftutter.takes
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.decodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterBoardBaseUrl

/**
 * NG・ピックアップ（原作 NGData。docs/ftutter-mode-research-round6-2026-10-13.md §4）。
 *
 * 保存は`compat.ftutter.NGList`（JSONの配列）。形は原作と同じ text・type・isReg・isActive・ita で、
 * 原作のバックアップ（第8段階の`.ftt`取り込み）の値をそのまま入れられる。他モードのNGには書かない。
 */
@Serializable
internal data class FtutterNgBoard(val name: String = "", val url: String = "")

@Serializable
internal data class FtutterNgRule(
    val text: String,
    val type: Int,
    val isReg: Boolean = false,
    val isActive: Boolean = true,
    /** null は全板。 */
    val ita: FtutterNgBoard? = null
)

internal enum class FtutterNgType(val stored: Int, val label: String) {
    TITLE(0, "NGタイトル"),
    WORD(1, "NGワード"),
    ID(2, "NGID・IP"),
    PICKUP(3, "ピックアップタイトル");

    companion object {
        fun of(rule: FtutterNgRule): FtutterNgType? = entries.firstOrNull { it.stored == rule.type }
    }
}

private val ngJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private val ngListSerializer = ListSerializer(FtutterNgRule.serializer())

/** 保存値を読む。原作の StringList（1行に1件のJSON）も読める。type 0〜3 以外は取り込まない。 */
internal fun parseFtutterNgList(raw: String?): List<FtutterNgRule> = readFtutterNgList(raw).items

/**
 * The NG rules and whether every stored one read. A list that does not decode as a whole is read rule by rule, so one
 * bad rule no longer reads as no rules (the next change then wrote that over the list); a rule left out is not whole.
 */
internal fun readFtutterNgList(raw: String?): com.valoser.futacha.shared.classic.StoredListRead<FtutterNgRule> {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return com.valoser.futacha.shared.classic.StoredListRead.Whole(emptyList())
    val rows: List<String> = if (text.startsWith("[")) {
        val array = runCatching { ngJson.parseToJsonElement(text) as? kotlinx.serialization.json.JsonArray }.getOrNull()
            ?: return com.valoser.futacha.shared.classic.StoredListRead.Unreadable
        array.map { it.toString() }
    } else {
        text.lines().filter { it.isNotBlank() }
    }
    val decoded = rows.mapNotNull { row -> row.trim().let { runCatching { ngJson.decodeFromString(FtutterNgRule.serializer(), it) }.getOrNull() } }
    return com.valoser.futacha.shared.classic.storedListRead(rows.size, decoded, decoded.filter { it.type in 0..3 && it.text.isNotEmpty() })
}

internal fun encodeFtutterNgList(rules: List<FtutterNgRule>): String = ngJson.encodeToString(ngListSerializer, rules)

/** 正規表現が作れるか。原作は検証せず、不正な`[`で本文やカタログが出なくなった。ここでは保存の前に断る。 */
internal fun ftutterRegexOrNull(pattern: String): Regex? = ngSearchRegexOrNull(pattern)

internal const val FTUTTER_NG_REGEX_INVALID = "正規表現が正しくありません"

internal const val FTUTTER_NG_REGEX_TOO_SLOW = "正規表現の照合に時間がかかりすぎます（繰り返しの入れ子などを見直してください）"

/**
 * 登録の検査。原作の3つ（空・5項目が同じものの重複・IDは「ID」か「IP」で始まる）に、正規表現の検証を足す。
 * 正規表現は、作れるかに加えて、照合に時間がかかりすぎないか（[ftutterRegexIsTooSlow]）も見る。問題が無ければ null。
 * `.ftt`から取り込むNGにも同じ検査をする。
 */
internal fun ftutterNgValidationError(rule: FtutterNgRule, existing: List<FtutterNgRule>): String? = when {
    rule.text.isEmpty() -> "文字列が空です！"
    rule in existing -> "既に同じものが存在します！"
    rule.type == FtutterNgType.ID.stored && !(rule.text.startsWith("ID") || rule.text.startsWith("IP")) ->
        "'ID:'または'IP:'を含めて入力してください！"
    rule.isReg && rule.type != FtutterNgType.ID.stored -> ftutterRegexProblem(rule.text)
    else -> null
}

/** 正規表現として使えない理由（作れない・照合に時間がかかりすぎる）。使えるなら null。 */
internal fun ftutterRegexProblem(pattern: String): String? {
    val regex = ftutterRegexOrNull(pattern) ?: return FTUTTER_NG_REGEX_INVALID
    return if (!ftutterRegexIsSafe(pattern, regex)) FTUTTER_NG_REGEX_TOO_SLOW else null
}

// ---- 正規表現の照合の時間制限 ----

/**
 * 1回の照合のまとまり（スレッドのレス全部・カタログの題名全部）で、1つのルールに使える時間の合計（長いスレで少しずつ遅い
 * ルールが積み重なるのを防ぐ）。まとまりごとに数え直す（[FtutterNgMatcher.beginPass]。再監査M6：照合器の寿命の間ずっと
 * 足していたので、更新を繰り返すと普通の正規表現まで止められた）。
 */
internal val FTUTTER_NG_REGEX_RULE_BUDGET: Duration = 2.seconds

/** NGの一覧に出す、そのルールが使われない理由（正規表現が作れない・照合に時間がかかる）。使われるなら null。 */
internal fun ftutterNgRuleProblem(rule: FtutterNgRule): String? = when {
    !rule.isReg || rule.type == FtutterNgType.ID.stored -> null
    else -> {
        // Tried here: a rule no post was compared with yet looked fine in the list.
        val regex = ftutterRegexOrNull(rule.text)
        when {
            regex == null -> CLASSIC_NG_REGEX_UNREADABLE_PROBLEM
            !ftutterRegexIsSafe(rule.text, regex) || ftutterIsSlowNgPattern(rule.text) -> CLASSIC_NG_REGEX_SLOW_PROBLEM
            else -> null
        }
    }
}

/** 板の範囲を比べる鍵（http・https、`futaba.php`、大文字小文字の違いをそろえる）。 */
internal fun ftutterNgBoardKey(url: String): String {
    val canonical = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl(url)?.canonicalBoardUrl
        ?: com.valoser.futacha.shared.site.canonicalizeSiteBoardUrl(url)?.canonicalUrl
    val base = canonical ?: if (url.contains("/res/")) url.substringBefore("/res/") + "/" else ftutterBoardBaseUrl(url)
    return base.substringAfter("://").lowercase()
}

/**
 * 1つの板で使う照合器。ルールごとに正規表現を1回だけ作り、作れないルールは飛ばす（原作のように全体を止めない）。
 * 文字列の照合は全角半角・かなの種類・大文字小文字を同一視する（ふたったー風の検索と同じ。原作は区別する）。
 * 正規表現とID/IPは正規化しない。
 *
 * 正規表現の照合には時間の制限がある（1回 [matchLimit]、1つのルールの合計 [ruleBudget]。待たされた時間は数えない）。1回の制限を
 * 過ぎたルールは、以後は使わない（[ftutterIsSlowNgPattern]）。合計を使い切ったルールは、そのまとまりの残りだけ判定できない
 * ものとし、何度も続いた時に使わなくする（[ftutterNgBudgetRanOut]）。どちらも[slowRules]に入る。照合は重くなり得るので、画面はメインスレッドの外で
 * 呼ぶ。[ensureActive]は照合の途中でも取り消しを見るためのもの。
 */
@OptIn(ExperimentalAtomicApi::class)
internal class FtutterNgMatcher(
    rules: List<FtutterNgRule>,
    boardUrl: String?,
    private val matchLimit: Duration = FTUTTER_NG_REGEX_MATCH_LIMIT,
    private val ruleBudget: Duration = FTUTTER_NG_REGEX_RULE_BUDGET,
    private val timeSource: TimeSource = ThreadWorkTime
) {
    private class Compiled(val rule: FtutterNgRule, val regex: Regex?, val normalized: String) {
        /** この照合器でこのルールの照合に使った時間（ナノ秒）。 */
        val spentNanos = AtomicLong(0L)

        /** 今のまとまりで、時間の合計を使い切った。 */
        val ranOut = AtomicBoolean(false)
    }

    private val compiled: List<Compiled> = run {
        val boardKey = boardUrl?.let(::ftutterNgBoardKey)
        rules.filter { rule ->
            rule.isActive && (rule.ita == null || rule.ita.url.isBlank() || (boardKey != null && ftutterNgBoardKey(rule.ita.url) == boardKey))
        }.mapNotNull { rule ->
            if (rule.isReg && rule.type != FtutterNgType.ID.stored) {
                ftutterRegexOrNull(rule.text)?.let { Compiled(rule, it, "") }
            } else {
                Compiled(rule, null, canonicalThreadSearchText(rule.text.lowercase()))
            }
        }
    }

    /** Whether the screen takes [text] by [c]: a match only ([NgRegexVerdict.takes]). */
    private fun matches(c: Compiled, text: String, ensureActive: () -> Unit, normalizedText: () -> String): Boolean =
        verdict(c, text, ensureActive, normalizedText).takes()

    /**
     * What [c] says about [text]. A rule that ran out of its time, or is too slow to use, is undetermined, not "not
     * there": it was read as "not there", so a post after the rule's time ran out was shown as if it had no NG word.
     */
    private fun verdict(c: Compiled, text: String, ensureActive: () -> Unit, normalizedText: () -> String): NgRegexVerdict {
        val regex = c.regex
            ?: return if (normalizedText().contains(c.normalized)) NgRegexVerdict.Match else NgRegexVerdict.NoMatch
        if (ftutterIsSlowNgPattern(c.rule.text)) return NgRegexVerdict.Undetermined
        // 照合を途中で止められない環境（Android）でも固まらないよう、使う前に試す（H1）。
        if (!ftutterRegexIsSafe(c.rule.text, regex)) return NgRegexVerdict.Undetermined
        val left = ruleBudget - c.spentNanos.load().nanoseconds
        if (!left.isPositive()) {
            if (!c.ranOut.exchange(true)) ftutterNgBudgetRanOut(c.rule.text)
            return NgRegexVerdict.Undetermined
        }
        val started = timeSource.markNow()
        return try {
            if (regex.containsMatchIn(FtutterDeadlineCharSequence(text, started + minOf(matchLimit, left), ensureActive))) {
                NgRegexVerdict.Match
            } else {
                NgRegexVerdict.NoMatch
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // 時間切れ（と JVM の深い再帰の StackOverflowError など）：判定できなかったものとし、以後は使わない。
            ftutterMarkSlowNgPattern(c.rule.text)
            NgRegexVerdict.Undetermined
        } finally {
            val _ = c.spentNanos.fetchAndAdd(started.elapsedNow().inWholeNanoseconds)
        }
    }

    /** What every rule of [type] says about [text], in order (for the checks of the rules themselves). */
    internal fun verdicts(type: FtutterNgType, text: String): List<NgRegexVerdict> {
        val normalized by lazy { canonicalThreadSearchText(text.lowercase()) }
        return ofType(type).map { verdict(it, text, {}) { normalized } }
    }

    /** 照合のまとまりを始める：ルールごとの時間の合計を数え直す。 */
    fun beginPass() {
        compiled.forEach { it.spentNanos.store(0L); it.ranOut.store(false) }
    }

    private fun ofType(type: FtutterNgType) = compiled.filter { it.rule.type == type.stored }

    private val titles = ofType(FtutterNgType.TITLE)
    private val words = ofType(FtutterNgType.WORD)
    private val ids = ofType(FtutterNgType.ID)
    private val pickups = ofType(FtutterNgType.PICKUP)

    val isEmpty: Boolean get() = compiled.isEmpty()

    /** ピックアップタイトルのルールがある。 */
    val hasPickups: Boolean get() = pickups.isNotEmpty()

    /** 照合に時間がかかりすぎて使わなくなった、または今のまとまりで判定しきれなかった正規表現のルール。 */
    val slowRules: List<FtutterNgRule>
        get() = compiled.filter { it.regex != null && (it.ranOut.load() || ftutterIsSlowNgPattern(it.rule.text)) }.map { it.rule }

    /** NGタイトル（カタログの題名だけ）。 */
    fun hidesTitle(title: String, ensureActive: () -> Unit = {}): Boolean {
        return matchingTitleRule(title, ensureActive) != null
    }

    fun matchingTitleRule(title: String, ensureActive: () -> Unit = {}): FtutterNgRule? {
        val normalized by lazy { canonicalThreadSearchText(title.lowercase()) }
        return titles.firstOrNull { matches(it, title, ensureActive) { normalized } }?.rule
    }

    /** ピックアップの一致語（登録順で最初に一致したもの）。 */
    fun pickupWord(title: String, ensureActive: () -> Unit = {}): String? {
        val normalized by lazy { canonicalThreadSearchText(title.lowercase()) }
        return pickups.firstOrNull { matches(it, title, ensureActive) { normalized } }?.rule?.text
    }

    /** NGワード（本文。行は改行でつなぐ）と NGID・IP（接頭辞を含むヘッダーの表示値との完全一致）。 */
    fun hidesPost(post: Post, ensureActive: () -> Unit = {}): Boolean {
        if (ids.isNotEmpty() && ftutterPosterIdentities(post).any { identity -> ids.any { it.rule.text == identity.display } }) return true
        if (words.isEmpty()) return false
        val body = ftutterNgWordText(post)
        val normalized by lazy { canonicalThreadSearchText(body.lowercase()) }
        return words.any { matches(it, body, ensureActive) { normalized } }
    }
}

/**
 * The text of [post] the NG words look in, and the text a rule made from the post starts with: one text, or the rule
 * hides everything but its own post (the menu's rule held the mark of a hidden run and the spaces at the line ends).
 */
internal fun ftutterNgWordText(post: Post): String = messageHtmlToPlainText(postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN))

/**
 * 照合の時に時間切れで使わなくなったルールを知らせる文。無ければ null。隠したくて登録した語なので、語そのものは出さない
 * （どのルールかは、NGの一覧に出る）。
 */
internal fun ftutterSlowNgNotice(rules: List<FtutterNgRule>): String? = rules.size.takeIf { it > 0 }
    ?.let { "照合に時間がかかるため使っていないNGの正規表現が${it}件あります。設定のNGの一覧で確かめられます" }

/** The patterns the person was told of, until the app ends: a screen opened again does not tell of them again. */
@OptIn(ExperimentalAtomicApi::class)
private val ftutterToldSlowPatterns = AtomicReference<Set<String>>(emptySet())

/** Those of [rules] nobody was told of yet; they count as told from here on. */
@OptIn(ExperimentalAtomicApi::class)
internal fun ftutterTakeUntoldSlowRules(rules: List<FtutterNgRule>): List<FtutterNgRule> {
    while (true) {
        val told = ftutterToldSlowPatterns.load()
        val fresh = rules.filter { it.text !in told }.distinctBy { it.text }
        if (fresh.isEmpty() || ftutterToldSlowPatterns.compareAndSet(told, told + fresh.map { it.text })) return fresh
    }
}

/** Tells of the NG expressions among [rules] that stopped, once each until the app ends; not at all while [enabled] is off. */
@Composable
internal fun FtutterSlowNgNoticeEffect(rules: List<FtutterNgRule>, enabled: Boolean, onNotice: (String) -> Unit) {
    val tell by rememberUpdatedState(onNotice)
    LaunchedEffect(rules, enabled) {
        if (enabled) ftutterSlowNgNotice(ftutterTakeUntoldSlowRules(rules))?.let(tell)
    }
}

/** スレッドでNGに当たったレス（連鎖がONなら、それを引用した返信を段ごとに）。 */
internal fun ftutterNgHiddenPosts(posts: List<Post>, matcher: FtutterNgMatcher, chain: Boolean, ensureActive: () -> Unit = {}): Set<Int> {
    if (matcher.isEmpty) return emptySet()
    matcher.beginPass()
    val direct = posts.indices.filter { matcher.hidesPost(posts[it], ensureActive) }.toSet()
    if (!chain || direct.isEmpty()) return direct
    val replies = ftutterReplyIndex(posts)
    val all = direct.toMutableSet()
    val queue = ArrayDeque(direct)
    while (queue.isNotEmpty()) {
        val at = queue.removeFirst()
        replies[posts[at].id].orEmpty().forEach { reply -> if (all.add(reply)) queue.addLast(reply) }
    }
    return all
}

/** ピックアップを効かせる並び順（原作`applyPickupOrderMode`。保存は`OrderMode.xxx`の列。未保存なら7つすべて）。 */
private val PICKUP_ORDER_NAMES = mapOf(
    "OrderMode.catalog" to FtutterOrder.CATALOG, "OrderMode.newnew" to FtutterOrder.NEW, "OrderMode.old" to FtutterOrder.OLD,
    "OrderMode.ooi" to FtutterOrder.MANY, "OrderMode.sukunai" to FtutterOrder.FEW, "OrderMode.ikioi" to FtutterOrder.MOMENTUM,
    "OrderMode.soudane" to FtutterOrder.SOUDANE
)

internal fun parseFtutterPickupOrders(raw: String?): Set<FtutterOrder> {
    if (raw == FTUTTER_PICKUP_ORDERS_NONE) return emptySet()
    val names = decodeFtutterList(raw) ?: return FtutterOrder.entries.toSet()
    return names.mapNotNull { PICKUP_ORDER_NAMES[it.trim()] }.toSet()
}

/** 何も選ばない時の保存値（監査L12：空の値は「未設定＝すべて」と読まれ、すべて外しても「全て」に戻っていた）。 */
internal const val FTUTTER_PICKUP_ORDERS_NONE = "\n"

internal fun encodeFtutterPickupOrders(orders: Set<FtutterOrder>): String =
    if (orders.isEmpty()) FTUTTER_PICKUP_ORDERS_NONE
    else encodeFtutterList(PICKUP_ORDER_NAMES.filterValues { it in orders }.keys.toList())

/** 1つの題名の照合の結果（NGタイトル・ピックアップの一致語・共通のカタログNG）。 */
internal class FtutterTitleNg(val hidden: Boolean, val pickup: String?, val commonHidden: Boolean, val reason: String? = null)

/** [items]の題名ごとの照合の結果。[matcher]・[commonWords]で作ったもの。 */
internal class FtutterCatalogTitleNg(
    val items: List<CatalogItem>,
    val matcher: FtutterNgMatcher,
    val commonWords: List<String>,
    val byTitle: Map<String, FtutterTitleNg>
) {
    fun isFor(items: List<CatalogItem>, matcher: FtutterNgMatcher, commonWords: List<String>): Boolean =
        this.items === items && this.matcher === matcher && this.commonWords == commonWords
}

/**
 * カタログの題名ごとに、NGタイトル・ピックアップ・共通のカタログNGを1回だけ照合する（正規表現もあり重いので、画面は
 * メインスレッドの外で呼ぶ）。検索語・並び順・非表示が変わっても、これはやり直さない。
 */
internal fun ftutterCatalogTitleNg(
    items: List<CatalogItem>,
    matcher: FtutterNgMatcher,
    commonWords: List<String>,
    ensureActive: () -> Unit = {}
): FtutterCatalogTitleNg {
    val needles = commonWords.map { it to normalizeCatalogSearchText(it) }.filter { it.second.isNotEmpty() }
    matcher.beginPass()
    val byTitle = HashMap<String, FtutterTitleNg>()
    items.forEach { item ->
        val title = item.title.orEmpty()
        if (title in byTitle) return@forEach
        ensureActive()
        val normalized = if (needles.isEmpty()) "" else normalizeCatalogSearchText(title)
        val titleRule = if (matcher.isEmpty) null else matcher.matchingTitleRule(title, ensureActive)
        val commonWord = needles.firstOrNull { normalized.contains(it.second) }?.first
        byTitle[title] = FtutterTitleNg(
            hidden = titleRule != null,
            pickup = if (matcher.isEmpty) null else matcher.pickupWord(title, ensureActive),
            commonHidden = commonWord != null,
            reason = if (titleRule != null) "NGタイトル${if (titleRule.isReg) "（正規表現）" else ""}: ${titleRule.text}"
                else commonWord?.let { "共通のカタログNG: $it" }
        )
    }
    return FtutterCatalogTitleNg(items, matcher, commonWords, byTitle)
}

/** カタログにNGタイトルとピックアップを当てた結果。 */
internal data class FtutterCatalogNgResult(
    val items: List<CatalogItem>,
    /** スレURL → ピックアップの一致語（印に出す）。 */
    val pickupWords: Map<String, String>,
    /** NGで消えたスレ（「非表示・NG」の画面に出す）。 */
    val ngRemoved: List<CatalogItem>,
    /** そのうち、画像NGで消えたスレのURL（理由を出す）。 */
    val pictureRemoved: Set<String> = emptySet()
)

/**
 * 原作の順（NGタイトル→ピックアップ）。ピックアップは、今の並び順が対象の時だけ、一致したスレを今の並びのまま先頭へ寄せ、
 * 一致語の印を付ける。対象でない時は寄せも印も行わない。
 */
internal fun ftutterApplyCatalogNg(
    items: List<CatalogItem>,
    matcher: FtutterNgMatcher,
    order: FtutterOrder,
    pickupOrders: Set<FtutterOrder>,
    titleNg: Map<String, FtutterTitleNg>? = null
): FtutterCatalogNgResult {
    if (matcher.isEmpty) return FtutterCatalogNgResult(items, emptyMap(), emptyList())
    val (removed, kept) = items.partition { item ->
        val title = item.title.orEmpty()
        titleNg?.get(title)?.hidden ?: matcher.hidesTitle(title)
    }
    if (order !in pickupOrders) return FtutterCatalogNgResult(kept, emptyMap(), removed)
    val words = LinkedHashMap<String, String>()
    kept.forEach { item ->
        val title = item.title.orEmpty()
        val known = titleNg?.get(title)
        (if (known != null) known.pickup else matcher.pickupWord(title))?.let { words[item.threadUrl] = it }
    }
    val picked = kept.filter { it.threadUrl in words }
    return FtutterCatalogNgResult(picked + kept.filter { it.threadUrl !in words }, words, removed)
}

/**
 * 今の並びで取れた[main]に無い、ピックアップに一致するスレを[many]（多順で取った一覧）から足す（may 1447450673：
 * 1000レスに届いたスレは上がらず沈み、カタログ順の300件から外れて、ピックアップしたスレが見えなくなっていた）。
 * 足したスレは末尾に置き、[ftutterApplyCatalogNg]が先頭へ寄せる。
 */
internal fun ftutterWithMissingPickups(
    main: List<CatalogItem>,
    many: List<CatalogItem>,
    matcher: FtutterNgMatcher,
    ensureActive: () -> Unit = {}
): List<CatalogItem> {
    if (!matcher.hasPickups || many.isEmpty()) return main
    val known = main.mapTo(HashSet()) { it.threadUrl }
    val extra = many.filter { item ->
        known.add(item.threadUrl) && !matcher.hidesTitle(item.title.orEmpty(), ensureActive) &&
            matcher.pickupWord(item.title.orEmpty(), ensureActive) != null
    }
    return if (extra.isEmpty()) main else main + extra
}

/** 保存されている一覧から[rule]を1件消す（監査M2：画面の古い一覧の位置で消さない）。 */
internal fun ftutterNgWithout(stored: List<FtutterNgRule>, rule: FtutterNgRule): List<FtutterNgRule> {
    val index = stored.indexOf(rule)
    return if (index < 0) stored else stored.filterIndexed { i, _ -> i != index }
}

/** 保存されている一覧の[old]を[saved]に置き換える。他で消されていれば何もしない。 */
internal fun ftutterNgReplaced(stored: List<FtutterNgRule>, old: FtutterNgRule, saved: FtutterNgRule): List<FtutterNgRule> {
    val index = stored.indexOf(old)
    return if (index < 0) stored else stored.mapIndexed { i, rule -> if (i == index) saved else rule }
}

/**
 * NGの一覧を変える口：変換は保存されている一覧に当てる。保存できた時だけ[savedNotice]を出し、上限に入らない時は理由を出して
 * 保存しない（監査A9・M2）。
 */
internal typealias FtutterNgEdit = (transform: (List<FtutterNgRule>) -> List<FtutterNgRule>, savedNotice: String?) -> Unit

/** 1件足しただけの時の知らせ（M55、原作「abc を追加しました」）。それ以外は null。 */
internal fun ftutterNgAddedNotice(before: List<FtutterNgRule>, after: List<FtutterNgRule>): String? {
    if (after.size != before.size + 1) return null
    // A set of the rules before: one look per rule (a list was walked for each, the count squared; audit C7).
    val known = before.toHashSet()
    val added = after.firstOrNull { it !in known } ?: return null
    return "${added.text} を追加しました"
}
