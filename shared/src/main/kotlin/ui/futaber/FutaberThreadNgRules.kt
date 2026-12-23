package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.network.BoardsOfRows
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.classic.classicImageNgDisplayTitle
import com.valoser.futacha.shared.classic.classicThreadReferenceDisplayValue
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl

/**
 * The thread rules ([futaberNgPrepare] applies them to every thread they are scoped to) that no other list of the
 * settings shows: post number, poster id, words (body and header, body only, header only) and the address of a
 * picture. They were made in ふたちゃ or としあき(仮) (or imported from the old app) and hid posts here without a way to
 * see or take them back. The look-alike picture rules ([ClassicNgKind.THREAD_IMAGE_PHASH]) have the "NG画像" list.
 */
internal val FUTABER_THREAD_DETAIL_NG_KINDS: Set<ClassicNgKind> = setOf(
    ClassicNgKind.THREAD_POST_NO,
    ClassicNgKind.THREAD_POSTER_ID,
    ClassicNgKind.THREAD_WORD,
    ClassicNgKind.THREAD_IGNORE,
    ClassicNgKind.THREAD_REFUSE,
    ClassicNgKind.THREAD_IMAGE
)

/** The rules of [FUTABER_THREAD_DETAIL_NG_KINDS], the newest first. */
internal fun futaberThreadDetailNgRules(rules: List<ClassicNgRule>): List<ClassicNgRule> =
    rules.filter { it.kind in FUTABER_THREAD_DETAIL_NG_KINDS }.sortedByDescending { it.createdAtEpochMillis }

/** What the rule hides by, in the words of the lists of the other modes. */
internal fun futaberThreadDetailNgKindLabel(kind: ClassicNgKind): String = when (kind) {
    ClassicNgKind.THREAD_POST_NO -> "レス番号"
    ClassicNgKind.THREAD_POSTER_ID -> "ID"
    ClassicNgKind.THREAD_WORD -> "語句（本文・ヘッダー）"
    ClassicNgKind.THREAD_IGNORE -> "語句（本文）"
    ClassicNgKind.THREAD_REFUSE -> "語句（ヘッダー）"
    ClassicNgKind.THREAD_IMAGE -> "画像のアドレス"
    else -> kind.name
}

/** What a rule's scope key stands for: a thread (its title) or a board (its name), keyed as the shared rules are. */
internal fun futaberThreadNgScopeTitles(
    history: List<ThreadHistoryEntry>,
    boards: List<BoardSummary>,
    /** Only these keys are needed; the history is not looked at further once all are found (L110). Null: every key. */
    wanted: Set<String>? = null
): Map<String, String> {
    val titles = HashMap<String, String>()
    val boardsOfRows = BoardsOfRows(boards)
    boards.forEach { board -> futaberNgScopeKey(board)?.let { if (it !in titles) titles[it] = board.name } }
    fun allFound() = wanted != null && wanted.all { it in titles }
    if (allFound()) return titles
    // Each board's canonical address is worked out once, not once per history row.
    val threadUrlPrefix = HashMap<String, String?>()
    for (entry in history) {
        val board = boardsOfRows.of(entry) ?: continue
        val prefix = threadUrlPrefix.getOrPut(board.id) { com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(board.url) }
        val threadUrl = prefix?.takeIf { com.valoser.futacha.shared.site.isSiteThreadId(it, entry.threadId) }
            ?.let { com.valoser.futacha.shared.site.siteThreadUrlOnBoard(it, entry.threadId) }
            ?: futaberHistoryThreadUrl(board, entry.threadId)
        // Rows that key to the same thread carry the same title; the first one is used.
        val threadKey = com.valoser.futacha.shared.site.compatTabKey(threadUrl)
        if (threadKey !in titles) {
            titles[threadKey] = entry.title.ifBlank { "(無題)" }
            if (wanted != null && threadKey in wanted && allFound()) break
        }
    }
    return titles
}

/** Where a rule applies: every thread, the thread or board [scopeTitles] knows by its key, or "スレ別" for a thread it does not know. */
internal fun futaberThreadDetailNgScopeLabel(rule: ClassicNgRule, scopeTitles: Map<String, String>): String = when {
    rule.scopeKey == "*" -> "全スレッド"
    else -> (scopeTitles[rule.scopeKey] ?: com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(rule.scopeKey)?.let {
        scopeTitles[com.valoser.futacha.shared.site.compatTabKey(it.canonicalUrl)] ?: it.canonicalUrl
    })?.takeIf { it.isNotBlank() } ?: "スレ別"
}

/**
 * One line of the list: the kind, the value, where it applies and the note. The note is left out when it is what the
 * value already shows (a word rule keeps the word as typed in its note).
 */
internal fun futaberThreadDetailNgRuleLabel(rule: ClassicNgRule, scopeTitles: Map<String, String>): String {
    val value = if (rule.kind == ClassicNgKind.THREAD_IMAGE) classicImageNgDisplayTitle(rule).trim()
    else classicThreadReferenceDisplayValue(rule).trim()
    val memo = rule.memo.trim().takeIf { it.isNotEmpty() && it != value }
    return listOfNotNull(
        futaberThreadDetailNgKindLabel(rule.kind),
        value.takeIf { it.isNotEmpty() },
        futaberThreadDetailNgScopeLabel(rule, scopeTitles),
        memo
    ).joinToString("　")
}
