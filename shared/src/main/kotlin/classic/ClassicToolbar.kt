package com.valoser.futacha.shared.classic

enum class ClassicToolbarSurface { CATALOG, THREAD, VIEWER, POST }

const val CLASSIC_REFERENCE_HELP_TITLE = "ヘルプ"

/** Semantic glyphs used by the reference toolbars. */
enum class ClassicToolbarGlyph {
    EDIT, SEND, REFRESH, SEARCH, SORT, BOARD, TABS, PRIVACY, NETWORK,
    CHECK_UPDATES, UNDO, HISTORY, FILTER, NG_TOGGLE, DRAWER, TOP,
    PAGE_UP, PAGE_DOWN, BOTTOM, GALLERY, BACK_TO_POST, SCROLL, CLOSE, AUTO_SCROLL,
    PREVIOUS, NEXT, SHARE, DOWNLOAD, ATTACH, UPLOAD, INFO, VOICE_INPUT,
    DEVICE_INFO, SCREEN, RESTORE_CLOSED, MORE
}

/**
 * Keep reference semantics separate from Compose icons so unrelated adjacent
 * actions cannot silently fall back to the same placeholder artwork.
 */
fun classicToolbarGlyph(key: String): ClassicToolbarGlyph = when (key) {
    "post", "pallete" -> ClassicToolbarGlyph.EDIT
    "send" -> ClassicToolbarGlyph.SEND
    "reload", "reset" -> ClassicToolbarGlyph.REFRESH
    "search" -> ClassicToolbarGlyph.SEARCH
    "sort" -> ClassicToolbarGlyph.SORT
    "board" -> ClassicToolbarGlyph.BOARD
    "tab" -> ClassicToolbarGlyph.TABS
    "privacy" -> ClassicToolbarGlyph.PRIVACY
    "bypass", "network_info" -> ClassicToolbarGlyph.NETWORK
    "check" -> ClassicToolbarGlyph.CHECK_UPDATES
    "undo" -> ClassicToolbarGlyph.UNDO
    "dropped" -> ClassicToolbarGlyph.HISTORY
    CLASSIC_THREAD_RESTORE_CLOSED_KEY -> ClassicToolbarGlyph.RESTORE_CLOSED
    "extract" -> ClassicToolbarGlyph.FILTER
    "quickng" -> ClassicToolbarGlyph.NG_TOGGLE
    "drawer" -> ClassicToolbarGlyph.DRAWER
    "top" -> ClassicToolbarGlyph.TOP
    "page_up" -> ClassicToolbarGlyph.PAGE_UP
    "page_down" -> ClassicToolbarGlyph.PAGE_DOWN
    "bottom" -> ClassicToolbarGlyph.BOTTOM
    "gallery" -> ClassicToolbarGlyph.GALLERY
    "back" -> ClassicToolbarGlyph.BACK_TO_POST
    "scroll" -> ClassicToolbarGlyph.SCROLL
    "close", "discard" -> ClassicToolbarGlyph.CLOSE
    "autoscroll" -> ClassicToolbarGlyph.AUTO_SCROLL
    "left", "previous" -> ClassicToolbarGlyph.PREVIOUS
    "right", "next" -> ClassicToolbarGlyph.NEXT
    "share" -> ClassicToolbarGlyph.SHARE
    "download" -> ClassicToolbarGlyph.DOWNLOAD
    "attach" -> ClassicToolbarGlyph.ATTACH
    "sio" -> ClassicToolbarGlyph.UPLOAD
    "info" -> ClassicToolbarGlyph.INFO
    "voice_input" -> ClassicToolbarGlyph.VOICE_INPUT
    "model_info" -> ClassicToolbarGlyph.DEVICE_INFO
    "screen" -> ClassicToolbarGlyph.SCREEN
    else -> ClassicToolbarGlyph.MORE
}

enum class ClassicToolbarRefreshTarget { CURRENT_CONTENT, OPEN_THREADS }

fun classicToolbarRefreshTarget(surface: ClassicToolbarSurface, key: String): ClassicToolbarRefreshTarget? = when {
    key == "reload" -> ClassicToolbarRefreshTarget.CURRENT_CONTENT
    key == "check" && surface in setOf(ClassicToolbarSurface.CATALOG, ClassicToolbarSurface.THREAD) ->
        ClassicToolbarRefreshTarget.OPEN_THREADS
    else -> null
}

data class ClassicToolbarMasterItem(
    val key: String,
    val label: String,
    val defaultActive: Boolean
)

data class ClassicToolbarItem(
    val key: String,
    val position: Int,
    val active: Boolean,
    /**
     * 参考アプリ 18-20's third state 「非表示」: neither on the toolbar nor in
     * the その他 menu. Only the thread toolbar offers it, as in 18-20.
     */
    val hidden: Boolean = false
)

/** The thread toolbar alone has the 18-20 state 「非表示」. */
fun classicToolbarOffersHidden(surface: ClassicToolbarSurface): Boolean = surface == ClassicToolbarSurface.THREAD

/** Commands that go to the その他 menu: off the toolbar and not hidden. */
fun classicToolbarMenuItems(items: List<ClassicToolbarItem>): List<ClassicToolbarItem> =
    items.filter { !it.active && !it.hidden }

/** Keys the その他 menu leaves out: on the toolbar, or hidden. */
fun classicToolbarKeysOutOfMenu(items: List<ClassicToolbarItem>): Set<String> =
    items.filter { it.active || it.hidden }.mapTo(mutableSetOf()) { it.key }

/** The 18-20 tap order: ツールバーに表示 → メニューに表示 → 非表示 → ツールバーに表示. */
fun ClassicToolbarItem.nextCompatToolbarState(): ClassicToolbarItem = when {
    active -> copy(active = false, hidden = false)
    !hidden -> copy(active = false, hidden = true)
    else -> copy(active = true, hidden = false)
}

fun classicToolbarStateLabel(item: ClassicToolbarItem): String = when {
    item.active -> "ツールバーに表示"
    item.hidden -> "非表示"
    else -> "メニューに表示"
}

val CLASSIC_TOOLBAR_MASTERS: Map<ClassicToolbarSurface, List<ClassicToolbarMasterItem>> = mapOf(
    ClassicToolbarSurface.CATALOG to listOf(
        ClassicToolbarMasterItem("post", "スレ立て", true),
        ClassicToolbarMasterItem("reload", "リロード", true),
        ClassicToolbarMasterItem("search", "スレッド検索", true),
        ClassicToolbarMasterItem("sort", "表示順", true),
        ClassicToolbarMasterItem("board", "板一覧", true),
        ClassicToolbarMasterItem("tab", "タブ一覧", true),
        ClassicToolbarMasterItem("privacy", "プライバシー", false),
        ClassicToolbarMasterItem("bypass", "通信の軽量化", false),
        ClassicToolbarMasterItem("check", "更新の確認", false),
        // This is CatalogActivity#getPrevCatalogData in reference app. Closed
        // thread restoration is a separate overflow-menu command.
        ClassicToolbarMasterItem("undo", "リロード前に戻す", true),
        // The dropped-thread list is part of the catalog's normal command
        // surface in reference app.  It must be reachable on a fresh install;
        // hiding it behind toolbar editing makes the feature appear absent.
        ClassicToolbarMasterItem("dropped", "消えたスレ", true),
        ClassicToolbarMasterItem("quickng", "NG切り替え", true),
        ClassicToolbarMasterItem("drawer", "ドロワーを開く", true)
    ),
    ClassicToolbarSurface.THREAD to listOf(
        ClassicToolbarMasterItem("post", "書き込み", true),
        ClassicToolbarMasterItem("reload", "リロード", true),
        ClassicToolbarMasterItem("undo", "リロード前に戻す", true),
        ClassicToolbarMasterItem("search", "レス検索", true),
        ClassicToolbarMasterItem("top", "ページ最上部へ", true),
        ClassicToolbarMasterItem("page_up", "1ページ上へ", true),
        ClassicToolbarMasterItem("page_down", "1ページ下へ", true),
        ClassicToolbarMasterItem("bottom", "ページ最下部へ", true),
        ClassicToolbarMasterItem("gallery", "画像一覧", true),
        ClassicToolbarMasterItem("tab", "タブ一覧", true),
        ClassicToolbarMasterItem("privacy", "プライバシー", false),
        ClassicToolbarMasterItem("extract", "レス抽出", true),
        ClassicToolbarMasterItem("bypass", "通信の軽量化", false),
        ClassicToolbarMasterItem("scroll", "スクロールバー", false),
        ClassicToolbarMasterItem("check", "更新の確認", false),
        ClassicToolbarMasterItem("close", "スレを閉じる", false),
        ClassicToolbarMasterItem("quickng", "NG切り替え", true),
        ClassicToolbarMasterItem("drawer", "ドロワーを開く", true),
        ClassicToolbarMasterItem("autoscroll", "オートスクロール", true),
        // reference app 18-20 adds this button, off by default.
        ClassicToolbarMasterItem(CLASSIC_THREAD_RESTORE_CLOSED_KEY, "閉じたスレを元に戻す", false)
    ),
    ClassicToolbarSurface.VIEWER to listOf(
        ClassicToolbarMasterItem("download", "保存する", true),
        ClassicToolbarMasterItem("search", "類似検索", true),
        ClassicToolbarMasterItem("back", "レスに戻る", true),
        ClassicToolbarMasterItem("gallery", "画像一覧", true),
        ClassicToolbarMasterItem("left", "前の画像", true),
        ClassicToolbarMasterItem("right", "次の画像", true),
        ClassicToolbarMasterItem("share", "画像を共有", false),
        ClassicToolbarMasterItem("info", "詳細情報", true),
        ClassicToolbarMasterItem("screen", "画面モード", false),
        ClassicToolbarMasterItem("privacy", "プライバシー", true)
    ),
    ClassicToolbarSurface.POST to listOf(
        ClassicToolbarMasterItem("send", "送信する", true),
        ClassicToolbarMasterItem("attach", "添付画像", true),
        ClassicToolbarMasterItem("pallete", "手書き", true),
        // 参考アプリ seeds the あぷ小 item as inactive.  It remains
        // available in the toolbar editor, but must not appear on a fresh
        // install until the user enables it.
        ClassicToolbarMasterItem("sio", "あぷ小", false),
        ClassicToolbarMasterItem("voice_input", "音声入力", false),
        ClassicToolbarMasterItem("network_info", "回線情報", false),
        ClassicToolbarMasterItem("model_info", "機種情報", false),
        ClassicToolbarMasterItem("reset", "リセット", false),
        ClassicToolbarMasterItem("discard", "内容の破棄", true)
    )
)

fun classicToolbarMaster(surface: ClassicToolbarSurface): List<ClassicToolbarMasterItem> =
    CLASSIC_TOOLBAR_MASTERS.getValue(surface)

/**
 * Catalog, thread and viewer keep their fixed overflow button even when every
 * command is visible.  The reference post form is the exception: its overflow
 * button exists only while at least one command is outside the toolbar.
 */
fun classicToolbarShowsOverflow(
    surface: ClassicToolbarSurface,
    items: List<ClassicToolbarItem>
): Boolean = surface != ClassicToolbarSurface.POST || classicToolbarMenuItems(items).isNotEmpty()

fun reconcileCompatToolbar(
    surface: ClassicToolbarSurface,
    persisted: List<ClassicToolbarItem>
): List<ClassicToolbarItem> {
    val master = classicToolbarMaster(surface)
    val masterByKey = master.associateBy(ClassicToolbarMasterItem::key)
    val canonicalPersisted = if (surface == ClassicToolbarSurface.VIEWER) {
        persisted.map { item ->
            when (item.key) {
                "previous" -> item.copy(key = "left")
                "next" -> item.copy(key = "right")
                else -> item
            }
        }
    } else persisted
    val offersHidden = classicToolbarOffersHidden(surface)
    val existing = canonicalPersisted
        .map { item -> if (item.hidden && (item.active || !offersHidden)) item.copy(hidden = false) else item }
        .asSequence()
        .filter { it.key in masterByKey }
        .distinctBy(ClassicToolbarItem::key)
        .sortedWith(compareBy<ClassicToolbarItem> { it.position }.thenBy { it.key })
        .toMutableList()
    if (existing.isEmpty()) {
        return master.mapIndexed { index, item -> ClassicToolbarItem(item.key, index, item.defaultActive) }
    }
    master.forEachIndexed { defaultIndex, item ->
        if (existing.none { it.key == item.key }) {
            existing.add(defaultIndex.coerceAtMost(existing.size), ClassicToolbarItem(item.key, defaultIndex, item.defaultActive))
        }
    }
    return existing.mapIndexed { index, item -> item.copy(position = index) }
}

fun validateCompatToolbar(
    surface: ClassicToolbarSurface,
    items: List<ClassicToolbarItem>
): Boolean {
    val keys = items.map(ClassicToolbarItem::key)
    return keys.size == keys.toSet().size &&
        keys.toSet() == classicToolbarMaster(surface).mapTo(mutableSetOf(), ClassicToolbarMasterItem::key) &&
        items.map(ClassicToolbarItem::position).toSet() == items.indices.toSet()
}
