package com.valoser.futacha.shared.repo

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.PageParseWarning
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger

const val CATALOG_DIAGNOSTIC_HTML_PATH = "diagnostics/debug_cat.html"

private val catalogTableStartRegex = Regex("""<table(?![A-Za-z0-9_])[^>]{0,700}(?<![A-Za-z0-9_])id[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['"]?cattable""", RegexOption.IGNORE_CASE)

// Any link to a thread inside the catalog's table, quoted or not, wherever it sits in its cell. The count used to take only
// a link right after a <td>, so a link inside <b> or after other text was missed by the parser and by this check at once.
private val catalogThreadLinkRegex = Regex(
    """<a(?![A-Za-z0-9_])[^>]{0,700}?(?<![A-Za-z0-9_])href[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['"]?[^'"${REGEX_SPACE}>]{0,700}?(?<![A-Za-z0-9_])res/(\p{Nd}+)\.html?""",
    RegexOption.IGNORE_CASE
)

/**
 * The threads the catalog's table links to, read apart from the parser: what the parser must have read for the list to be
 * whole. Empty when the page has no catalog table.
 */
fun catalogThreadIdsInTable(html: String): Set<String> {
    val start = catalogTableStartRegex.find(html)?.range?.first ?: return emptySet()
    val end = html.indexOf("</table>", start, ignoreCase = true).takeIf { it != -1 } ?: html.length
    return catalogThreadLinkRegex.eachMatch(html.subSequence(start, end)).mapTo(LinkedHashSet()) { it.groupValues[1] }
}

fun countCatalogThreadAnchors(html: String): Int = catalogThreadIdsInTable(html).size

internal suspend fun attachCatalogDiagnostics(
    html: String,
    parsed: CatalogPageContent,
    fileSystem: FileSystem?
): CatalogPageContent {
    val expected = catalogThreadIdsInTable(html)
    if (expected.isEmpty()) return parsed
    val parsedIds = parsed.items.mapTo(HashSet()) { it.id }
    // Every thread the table links to was read; the counts alone let one thread read twice hide one not read.
    if (parsedIds.containsAll(expected)) return parsed
    val expectedCount = expected.size

    val saved = fileSystem
        ?.writeString(CATALOG_DIAGNOSTIC_HTML_PATH, html)
        ?.isSuccess == true
    val reason = buildString {
        append("カタログの全件取得失敗（HTML ")
        append(expectedCount)
        append("件 / 解析 ")
        append(parsed.items.size)
        append("件）")
        if (saved) append("。検証用ログ debug_cat.html を保存しました")
    }
    Logger.w("DefaultBoardRepository", reason)
    return parsed.copy(
        parseWarning = parsed.parseWarning.copy(
            isTruncated = true,
            reason = reason,
            diagnosticPath = CATALOG_DIAGNOSTIC_HTML_PATH
        )
    )
}
