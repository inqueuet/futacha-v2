package com.valoser.futacha.shared.classic.ftutter

internal fun parseFtutterTabs(p: Map<String, String>): FtutterTabs {
    val urls = decodeFtutterList(p[FtutterKeys.TABS]).orEmpty().map { ftutterCanonicalThreadUrl(it) }.filter { it.isNotBlank() }.distinct()
    val opening = p[FtutterKeys.OPENING]?.let { ftutterCanonicalThreadUrl(it) }.orEmpty()
    return FtutterTabs(urls, if (opening in urls) opening else urls.firstOrNull().orEmpty())
}

/** 保護したスレッドのURL（`compat.ftutter.protected`）。 */
internal fun parseFtutterProtected(p: Map<String, String>): Set<String> =
    decodeFtutterList(p[FtutterKeys.PROTECTED]).orEmpty().map { ftutterCanonicalThreadUrl(it) }.toSet()

// ---- 履歴の保存数（原作 rirekiLimit。docs/ftutter-mode-research-round6-2026-10-13.md §3） ----

/** 設定「履歴の保存数（保護したタブは除く）」。原作のバックアップの実数（"200.0"）も読む。 */
internal fun ftutterHistoryLimit(p: Map<String, String>): Int =
    p[FtutterKeys.HISTORY_LIMIT]?.trim()?.toDoubleOrNull()?.takeIf { !it.isNaN() }?.toInt()
        ?.takeIf { it in FTUTTER_HISTORY_LIMIT_RANGE } ?: FTUTTER_HISTORY_LIMIT_DEFAULT

/**
 * タブ・ドロワー（原作 TabsProvider・Drawer。docs/ftutter-mode-research-round6-2026-10-13.md §3）。
 *
 * タブはスレッドURLの列（`compat.ftutter.tabs`、改行区切り）と、開いているURL（`compat.ftutter.opening`）だけを持つ。
 * 題名・サムネ・件数は共有の履歴から引く。他モードのタブには書かない。
 */
internal data class FtutterTabs(val urls: List<String>, val opening: String)

internal const val FTUTTER_HISTORY_LIMIT_DEFAULT = 200

internal val FTUTTER_HISTORY_LIMIT_RANGE = 0..1000
