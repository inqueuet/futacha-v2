package com.valoser.futacha.shared.classic.futaber

/** Keys of ふたばー-only settings. The store accepts only `compat.`-prefixed keys. */
internal object FutaberPreferenceKeys {
    const val CATALOG_DISPLAY_STYLE = "compat.futaber.catalog.displayStyle"
    const val CATALOG_SORT = "compat.futaber.catalog.sort"
    /** The sort order of each board (board id -> catalog mode, a JSON object), while "板ごとに表示順序を記憶" is on. */
    const val CATALOG_SORT_BY_BOARD = "compat.futaber.catalog.sortByBoard"
    const val THEME = "compat.futaber.theme"
    const val LAST_BOARD_ID = "compat.futaber.lastBoardId"
    const val TABS = "compat.futaber.tabs"
    const val DRAFTS = "compat.futaber.drafts"
    /** The writing screen's "ペーストボード" (FutaberPasteboard.kt); names files of this device, so it is left out of backups. */
    const val PASTEBOARD = "compat.futaber.pasteboard"
    const val FAVORITES = "compat.futaber.favorites"
    /** The posts of each thread this person had seen when they last left it (see [FutaberSeenCount]). */
    const val SEEN = "compat.futaber.seen"
    const val POST_NAME = "compat.futaber.post.name"
    const val POST_EMAIL = "compat.futaber.post.email"
    const val POST_CONFIRM = "compat.futaber.post.confirm"
    /** L-B8 (C43): 書き込み設定「画像の品質」, [FutaberImageQuality.persisted] (nothing stored = 高品質, as before). */
    const val POST_IMAGE_QUALITY = "compat.futaber.post.imageQuality"
    /** L-B10 (S24): the manage panel's category chosen last ([FutaberManageCategory.persisted]; nothing stored = 履歴). */
    const val MANAGE_CATEGORY = "compat.futaber.manageCategory"
}
