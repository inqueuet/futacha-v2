package com.valoser.futacha.shared.model

import com.valoser.futacha.shared.text.REGEX_SPACE

/** Categories reported by Futaba itself; missing details must not be guessed. */
enum class PostDeletionKind(val label: String, val notice: String) {
    THREAD_OWNER("スレ主", "スレッドを立てた人によって削除されました"),
    AUTHOR("投稿者本人", "書き込みをした人によって削除されました"),
    ADMINISTRATOR("管理者", "管理者によって削除されました"),
    ISOLATED("隔離", "削除依頼によって隔離されました"),
    UNKNOWN("種類不明", "削除されました")
}

/**
 * The sentences the site puts on a post whose content it took away. Every reader of a body (the parser, the read-aloud
 * of each mode, the lines offered for a quote, the search for copied posts) asks here: five hand-written lists of them
 * differed, each lacking another one.
 */
val siteRemovalNotices: List<String> =
    listOf(PostDeletionKind.THREAD_OWNER, PostDeletionKind.AUTHOR, PostDeletionKind.ADMINISTRATOR).map { it.notice }

/** The site's sentence about the post, not the poster's words: a removal's or the isolation's (whose body stays readable). */
fun isSiteNoticeLine(line: String): Boolean {
    val text = line.trim()
    return text.startsWith(PostDeletionKind.ISOLATED.notice) || siteRemovalNotices.any(text::startsWith) ||
        text.startsWith(OTHER_CLIENTS_ADMINISTRATOR_NOTICE)
}

/** The wording the original of としあき(仮) looks for; the site writes 管理者. */
private const val OTHER_CLIENTS_ADMINISTRATOR_NOTICE = "管理人によって削除"

/** The whole body the administrator leaves in place of a post taken away (red, under the same name), with no sentence. */
private const val ADMINISTRATOR_BODY = "なー"

/**
 * The administrator's own writing (「なー」 and the like): the whole body is one bold text in red, which a poster cannot
 * write, and is none of the site's sentences about the post. A dice result is red too, but neither bold nor the whole.
 */
private val administratorBodyStart = Regex(
    """[${REGEX_SPACE}]*<font[${REGEX_SPACE}]+color[${REGEX_SPACE}]*=[${REGEX_SPACE}]*["']?#?ff0000["']?[${REGEX_SPACE}]*>[${REGEX_SPACE}]*<b>""",
    RegexOption.IGNORE_CASE
)
private val administratorBodyEnd = Regex("""[${REGEX_SPACE}]*</font>(?:[${REGEX_SPACE}]|<br[^>]{0,20}>)*""", RegexOption.IGNORE_CASE)
private val administratorBodyTag = Regex("""<[^>]{0,200}>""")

fun isAdministratorWriting(messageHtml: String): Boolean {
    // Nearly every body stops here: the check runs for each post shown.
    if (messageHtml.length > 4_000 || !messageHtml.contains("<b>", ignoreCase = true)) return false
    val start = administratorBodyStart.matchAt(messageHtml, 0)?.range?.last?.plus(1) ?: return false
    val end = messageHtml.indexOf("</b>", start, ignoreCase = true)
    if (end < 0 || administratorBodyEnd.matchAt(messageHtml, end + "</b>".length)?.range?.last != messageHtml.lastIndex) return false
    val lines = messageHtml.substring(start, end).split(administratorBodyTag).map(String::trim).filter(String::isNotEmpty)
    return lines.isNotEmpty() && lines.none(::isSiteNoticeLine)
}

fun postDeletionKind(plainMessage: String, isDeleted: Boolean, isIsolated: Boolean): PostDeletionKind? {
    if (isIsolated) return PostDeletionKind.ISOLATED
    if (!isDeleted) return null
    return plainMessage.lineSequence().map(String::trim)
        .mapNotNull { line -> PostDeletionKind.entries.firstOrNull { it.notice == line } }
        .firstOrNull()
        ?: if (plainMessage.trim() == ADMINISTRATOR_BODY) PostDeletionKind.ADMINISTRATOR else PostDeletionKind.UNKNOWN
}

/** Only whole server-notice lines are styled. Quoted notices remain quotes. */
fun postDeletionNoticeRanges(plainMessage: String): List<IntRange> = buildList {
    var offset = 0
    plainMessage.lineSequence().forEach { line ->
        val trimmed = line.trim()
        if (PostDeletionKind.entries.any { it.notice == trimmed }) {
            val start = offset + line.indexOf(trimmed)
            add(start until start + trimmed.length)
        }
        offset += line.length + 1
    }
}

private val deletedCountRegex = Regex("""削除された記事が[${REGEX_SPACE}]*(\p{Nd}+)[${REGEX_SPACE}]*件あります[.。]?(?:[${REGEX_SPACE}]*見る)?""")

fun threadNoticeWithoutDeletionCount(notice: String?): String? = notice
    ?.replace(deletedCountRegex, "")?.trim()?.takeIf(String::isNotEmpty)

fun threadDeletionSummary(notice: String?, kinds: List<PostDeletionKind>): String? {
    val serverCount = notice?.let { deletedCountRegex.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 0
    val total = maxOf(serverCount, kinds.size)
    if (total == 0) return null
    val counts = kinds.groupingBy { it }.eachCount().toMutableMap()
    // A partial/cache response can retain the total without all deleted bodies.
    counts[PostDeletionKind.UNKNOWN] = (counts[PostDeletionKind.UNKNOWN] ?: 0) + total - kinds.size
    val details = PostDeletionKind.entries.mapNotNull { kind ->
        counts[kind]?.takeIf { it > 0 }?.let { "${kind.label}：${it}件" }
    }.joinToString("／")
    val label = if (PostDeletionKind.ISOLATED in kinds) "削除・隔離されたレス" else "削除されたレス"
    return "$label：${total}件（$details）"
}
