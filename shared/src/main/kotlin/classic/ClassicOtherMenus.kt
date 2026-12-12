package com.valoser.futacha.shared.classic



enum class ClassicOtherMenuRoute {
    CATALOG_ROOT,
    CATALOG_NG,
    CATALOG_EXTRACT,
    THREAD_ROOT,
    THREAD_SAVE,
    THREAD_NG,
    THREAD_URL,
    THREAD_EXTRACT
}

/** 参考アプリ 18-20's thread toolbar key for 閉じたスレを元に戻す. */
const val CLASSIC_THREAD_RESTORE_CLOSED_KEY = "restoreclosed"

data class ClassicOtherMenuItem(
    val key: String,
    val label: String,
    val childRoute: ClassicOtherMenuRoute? = null,
    val enabled: Boolean = true,
    val deferredExternalBackend: Boolean = false
)

fun classicCatalogOtherMenu(
    route: ClassicOtherMenuRoute,
    ngEnabled: Boolean,
    replyPriorityEnabled: Boolean,
    showNonPriority: Boolean,
    canUndoClose: Boolean,
    cacheEnabled: Boolean? = null,
    activeToolbarKeys: Set<String> = emptySet(),
    /** Adds the shared NG lists (ふたちゃ・ふたばー風) at the end of the NG menu. Off by default: the menu stays as it is. */
    commonNgEnabled: Boolean = false
): List<ClassicOtherMenuItem> = when (route) {
    ClassicOtherMenuRoute.CATALOG_ROOT -> listOf(
        ClassicOtherMenuItem("extract", "監視ワード"),
        ClassicOtherMenuItem("ng", "NG管理", ClassicOtherMenuRoute.CATALOG_NG),
        ClassicOtherMenuItem("watcher", "巡回検索"),
        ClassicOtherMenuItem("cache", "過去スレ検索"),
        ClassicOtherMenuItem("external", "外部アプリ"),
        ClassicOtherMenuItem("display", "表示の切り替え"),
        ClassicOtherMenuItem("top", "一番上に行く"),
        ClassicOtherMenuItem("privacy", "プライバシー"),
        ClassicOtherMenuItem("bypass", "通信の軽量化", deferredExternalBackend = true),
        ClassicOtherMenuItem("check", "更新の確認"),
        ClassicOtherMenuItem("undo", "閉じたスレを元に戻す", enabled = canUndoClose)
    )

    ClassicOtherMenuRoute.CATALOG_NG -> listOf(
        ClassicOtherMenuItem("ng_refuse", "NGスレッド"),
        ClassicOtherMenuItem("ng_ignore", "NGワード"),
        ClassicOtherMenuItem("ng_image", "NG画像"),
        ClassicOtherMenuItem("ng_toggle", if (ngEnabled) "無効にする" else "有効にする"),
        ClassicOtherMenuItem(
            "reply_priority_toggle",
            if (replyPriorityEnabled) "レス数優先を無効にする" else "レス数優先を有効にする"
        ),
        ClassicOtherMenuItem(
            "non_priority_toggle",
            if (showNonPriority) "レス数非優先を隠す" else "レス数非優先を表示する"
        )
    ) + classicCommonNgMenuItems(commonNgEnabled)

    // reference app's catalog_extract_menu is a separate screen with its own
    // search/add/clear actions.  The Compose implementation reuses the same
    // rule editor, but keeps this route so the entry point and Back behavior
    // match the reference app.
    ClassicOtherMenuRoute.CATALOG_EXTRACT -> listOf(
        ClassicOtherMenuItem("extract_search", "検索"),
        ClassicOtherMenuItem("extract_add", "新規追加"),
        ClassicOtherMenuItem("extract_clear", "全て削除")
    )

    else -> emptyList()
}.filterNot { item ->
    route == ClassicOtherMenuRoute.CATALOG_ROOT && item.key in activeToolbarKeys
}

fun classicThreadOtherMenu(
    route: ClassicOtherMenuRoute,
    ngEnabled: Boolean,
    canUndoClose: Boolean,
    ngCount: Int,
    cacheEnabled: Boolean? = null,
    activeToolbarKeys: Set<String> = emptySet(),
    /** Offers the MHT formats in the save menu. Off by default so the reference menu stays exactly as it is. */
    mhtEnabled: Boolean = false,
    /** Adds the shared NG lists (ふたちゃ・ふたばー風) at the end of the NG menu. Off by default: the menu stays as it is. */
    commonNgEnabled: Boolean = false
): List<ClassicOtherMenuItem> = when (route) {
    ClassicOtherMenuRoute.THREAD_ROOT -> listOf(
        ClassicOtherMenuItem("save", "ページを保存", ClassicOtherMenuRoute.THREAD_SAVE),
        ClassicOtherMenuItem("top", "ページ最上部へ"),
        ClassicOtherMenuItem("page_up", "1ページ上へ"),
        ClassicOtherMenuItem("page_down", "1ページ下へ"),
        ClassicOtherMenuItem("bottom", "ページ最下部へ"),
        ClassicOtherMenuItem("ng", "NG管理", ClassicOtherMenuRoute.THREAD_NG),
        ClassicOtherMenuItem("url", "URL", ClassicOtherMenuRoute.THREAD_URL),
        ClassicOtherMenuItem("read_aloud", "読み上げ"),
        ClassicOtherMenuItem("autoscroll", "オートスクロール"),
        ClassicOtherMenuItem("privacy", "プライバシー"),
        ClassicOtherMenuItem("search", "レス検索"),
        ClassicOtherMenuItem("extract", "レス抽出", ClassicOtherMenuRoute.THREAD_EXTRACT),
        ClassicOtherMenuItem("bypass", "通信の軽量化", deferredExternalBackend = true),
        ClassicOtherMenuItem("cache", "過去ログ検索"),
        ClassicOtherMenuItem("check", "更新の確認"),
        ClassicOtherMenuItem("close", "スレを閉じる"),
        // Keyed like the toolbar's own button (18-20 "restoreclosed"); the
        // toolbar's "undo" is リロード前に戻す and must not hide this item.
        ClassicOtherMenuItem(CLASSIC_THREAD_RESTORE_CLOSED_KEY, "閉じたスレを元に戻す", enabled = canUndoClose)
    )

    ClassicOtherMenuRoute.THREAD_SAVE -> listOf(
        ClassicOtherMenuItem("save_html", "HTML"),
        ClassicOtherMenuItem("save_thumb", "HTMLとサムネイル"),
        ClassicOtherMenuItem("save_all", "HTMLと全ての画像"),
        ClassicOtherMenuItem("save_images_zip", "メディアのみ(ZIP)"),
        ClassicOtherMenuItem("save_images_folder", "メディアのみ(フォルダ)")
    ) + if (mhtEnabled) listOf(
        ClassicOtherMenuItem("save_mht_thumb", "MHT(1ファイル・サムネイル)"),
        ClassicOtherMenuItem("save_mht_all", "MHT(1ファイル・全画像)")
    ) else emptyList()

    ClassicOtherMenuRoute.THREAD_NG -> listOf(
        ClassicOtherMenuItem("ng_refuse", "NGヘッダー"),
        ClassicOtherMenuItem("ng_ignore", "NGワード"),
        ClassicOtherMenuItem("ng_image", "NG画像"),
        ClassicOtherMenuItem("ng_toggle", if (ngEnabled) "無効にする" else "有効にする")
    ) + classicCommonNgMenuItems(commonNgEnabled)

    ClassicOtherMenuRoute.THREAD_URL -> listOf(
        ClassicOtherMenuItem("url_browser", "ブラウザ"),
        ClassicOtherMenuItem("url_copy", "コピー"),
        ClassicOtherMenuItem("url_share", "共有"),
        ClassicOtherMenuItem("url_ftbucket", "FTBucketに登録"),
        ClassicOtherMenuItem("url_tsumamne", "つまんね。に登録"),
        ClassicOtherMenuItem("url_forest", "ふたばフォレストで開く"),
        ClassicOtherMenuItem("url_futapo", "ふたポで開く")
    )

    ClassicOtherMenuRoute.THREAD_EXTRACT -> listOf(
        ClassicOtherMenuItem("extract_own", "自分の書き込み"),
        ClassicOtherMenuItem("extract_saidane", "そうだねが多い"),
        ClassicOtherMenuItem("extract_replies", "返信が多い"),
        ClassicOtherMenuItem("extract_deleted", "削除されたレス"),
        ClassicOtherMenuItem("extract_url", "URLを含むレス"),
        ClassicOtherMenuItem("extract_image", "画像レス"),
        ClassicOtherMenuItem("extract_keyword", "キーワード"),
        ClassicOtherMenuItem("extract_ng", "NG非表示のレス")
    )

    else -> emptyList()
}.filterNot { item ->
    route == ClassicOtherMenuRoute.THREAD_ROOT && item.key in activeToolbarKeys
}

private fun classicCommonNgMenuItems(enabled: Boolean): List<ClassicOtherMenuItem> =
    if (enabled) listOf(ClassicOtherMenuItem("ng_common", "共通NG（ふたちゃ・ふたばー風と共有）")) else emptyList()
