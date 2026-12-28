package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.image.THUMBNAIL_GIF_ANIMATION_PREFERENCE_KEY

/*
 * The help's 設定画面 section. Its rows, their names, their order and what each starts as come from the data the settings
 * screens are drawn from, so a setting that is added, renamed, moved or taken away changes the help with it; only what
 * a setting does is written here, and SettingsHelpTest fails for one that has no words. The section written by hand
 * described settings that no longer existed and left out most of those that did.
 */

/** What each setting does, by its preference key (a row without one is known by its title). */
internal val settingsHelpTexts: Map<String, String> = mapOf(
    // デザイン
    "designTheme" to "画面の色を変えます",
    "designNavigationBar" to "画面の一番下のナビゲーションバーの色です。ONでカラーテーマの背景色、OFFでツールバーと同じ色にします",
    "designLoading" to "読み込み中に出る印を変えます",
    "dummyCustomFont" to "文字の書体を、端末にあるファイル（ttf・otf形式）に変えます",
    "designTabSelectorLocation" to "タブ一覧の帯を、ツールバーと並べて二段にするか、ツールバーの上に重ねるかを選びます",
    "designTabSelectorOpened" to "画面を開いた時から、タブ一覧の帯を出します",
    TOSHIAKI_TAB_SELECTOR_SCALE_KEY to "タブ一覧の帯を大きくします。ふたちゃと同じ値を使います",
    "designTextColor" to "文字の色です。「自動」はカラーテーマに合わせます",
    // コントロール
    "controlCatalogVolumeKey" to "カタログで音量キーを押した時の動きです",
    "controlCatalogLongTap" to "カタログのスレッドを長押しした時の動きです",
    "controlPostTapBehavior" to "「タップで関連レス・長押しでメニュー」にすると、レスを押した時に、そのレスと引用元・返信をまとめて表示します",
    "controlThreadVolumeKey" to "スレッドで音量キーを押した時の動きです",
    "controlTouchScroll" to "スレッドの上の方を押すと上へ、下の方を押すと下へ、約1画面分動きます",
    "controlTouchOpenDrawer" to "レスを押すとドロワーを開きます",
    "controlThreadCloseBack" to "スレッドを閉じた時に、次のタブを開かずに前の画面へ戻ります",
    "controlTabSelectorLongTap" to "タブ一覧のタブを長押しした時の動きです",
    "controlPostConfirm" to "書き込みを送る前に確認を出します",
    "controlViewerSwipeClose" to "画像ビューアを下へ大きくスワイプすると閉じます",
    "controlCloseToastDuration" to "2つ以上のタブをまとめて閉じた時に「元に戻す」を出しておく時間です（1000で1秒）。0にすると出しません",
    TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY to "レスのメニューの「クイック」を押した時に、送っていない書きかけがあったらどうするかです。「消して引用だけにする」は、書きかけの題名・本文・添付を消して、引用だけで書き始めます",
    "controlPostDestinationConfirm" to "ほかの板へ書くつもりだったように見える書き込みを、送る前に確認します（img板の「としあき」など）",
    TOSHIAKI_THREAD_EDGE_SWIPE_BACK_KEY to "スレッドの左端から右へスワイプした時に、ドロワーを開かずに前の画面へ戻ります",
    TOSHIAKI_VIEWER_DOUBLE_TAP_ZOOM_KEY to "画像を2回押すと、押した所を拡大し、もう一度で元に戻します。OFFの間は、全体表示・横幅に合わせる・原寸を順に切り替えます",
    // ストレージ
    "dummyDownloadDir" to "スレッドや画像を保存するフォルダです。未設定の時は、保存する時に選びます",
    "dummyDrawingDir" to "手書きの画像を残すフォルダです。未設定の時は、添付のための一時保存だけをします",
    com.valoser.futacha.shared.ui.board.PHOTO_SAVE_PLACE_PREFERENCE_KEY to "画像・動画を1つずつ保存する時の保存先です。「ファイル」か「写真」にすると、毎回の確認を出さずに保存します",
    "commonImageCache" to "画像キャッシュの上限です。超えると、長く使っていない画像から自動で削除します",
    "dummyImageCacheLocation" to "画像キャッシュを置く所です。外部SDカードは、使える端末でだけ選べます。選んだ所に書き込めない時は、内部ストレージに置きます",
    "dummyImageCacheClear" to "読み込み済みの画像キャッシュを削除します。保存した画像やスレッドの本文は消えません",
    "commonCatalogImageCache" to "カタログの画像キャッシュの上限です",
    "dummyCatalogImageCacheLocation" to "カタログの画像キャッシュを置く所です。選んだ所に書き込めない時は、内部ストレージに置きます",
    "commonThreadCache" to "端末に残すスレッドの本文の上限です。超えると、長く開いていないスレッドの本文から自動で削除します（お気に入りと表示中のスレッドは残します）",
    "dummyThreadCacheClear" to "端末に残したスレッドの本文を削除します。タブ・履歴・下書きは消えません",
    "dummyAttachFileClear" to "添付などの一時ファイルを削除します。下書きに添付した画像は、選び直しになります",
    // バックグラウンド
    "backgroundThreadExistCheck" to "しばらく更新されていないスレッドが落ちていないかを確かめ、一覧に出します",
    "backgroundThreadUpdateCheck" to "カタログからレス数を取得し、増えた分を一覧やツールバーに出します",
    // ネットワーク
    TOSHIAKI_CACHE_ENABLED_KEY to "レスの多いスレッドを、キャッシュサーバーから取得します。詳しくは「ネットワーク」を確認してください",
    TOSHIAKI_CACHE_STATUS_KEY to "キャッシュサーバーに繋がるかを確かめます",
    TOSHIAKI_CACHE_BASE_URL_KEY to "キャッシュサーバーの接続先を変えます。ふつうは変える必要はありません",
    "networkImageParallel" to "画像を同時に何枚まで取得するかです。減らすと1枚ずつは速くなりますが、画面全体が出そろうまでは遅くなります",
    com.valoser.futacha.shared.ui.image.HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY to "サムネイルを大きく出す時に、元画像を使います。詳しくは「サムネイルの画質（高画質表示）」を確認してください",
    THUMBNAIL_GIF_ANIMATION_PREFERENCE_KEY to "元画像を使うサムネイルのうち、動くGIFを動かします",
    // カタログ画面
    "catalogPullToRefresh" to "一覧を引っ張ると更新します",
    "catalogFastScroll" to "端のつまみを引いて、速く移動できます",
    "delayFewReplies" to "決めた数以上のレスがあるスレッドを先に、少ないスレッドを後に並べます。0では並べ替えません",
    "catalogThumbCrop" to "画像を枠いっぱいに切り抜いて表示します",
    "catalogEco" to "カタログで小さい画像を使います。通信量は減りますが、粗くなります",
    "catalogMobileEco" to "携帯回線など従量制の回線の間だけ、小さい画像を使います",
    "commonPrivacyAlpha" to "プライバシーモードの間に、画像をどれだけ薄くするかです",
    "catalogGridViewResCountOnThumb" to "グリッドビューで、レス数を画像の上に出します",
    "catalogGridViewTitleLength" to "グリッドビューに出すタイトルの文字数です",
    TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY to "画像NGを使っている時、新しい画像を調べている間に「NG画像判定中...」を出します。OFFにしても画像NGは働きます",
    "catalogGridViewTitleFontSize" to "グリッドビューのタイトルの文字の大きさです",
    "catalogGridViewPortraitClmNum" to "画面が縦の時に並べる列の数です",
    "catalogGridViewLandscapeClmNum" to "画面が横の時に並べる列の数です",
    "catalogListViewTitleLength" to "リストビューに出すタイトルの文字数です",
    "catalogListViewTitleFontSize" to "リストビューのタイトルの文字の大きさです",
    "catalogListViewLineNum" to "リストビューで画面に並べる数の目安です。増やすと1行が低くなります",
    com.valoser.futacha.shared.ui.CatalogListPictureScale.KEY to "リストビューの画像を大きくします。ふたちゃと同じ値を使います",
    "catalogOpenWithReload" to "カタログを開くたびに更新します。OFFの間は、前に取得した内容があればそれを表示します",
    TOSHIAKI_CATALOG_ENTRY_REFRESH_KEY to "板一覧からカタログを開いた時だけ、更新して先頭へ移ります",
    THREAD_RELOAD_ON_OPEN_KEY to "スレッドを開いた時に、新しいレスを取得します",
    "catalogThreadSize" to "カタログに取得するスレッドの数です",
    "catalogFindThreadDeleted" to "更新で一覧から消えたスレッドが、落ちたのか隔離されたのかを調べます。カタログの順の「隔離」に並ぶのは、ここで調べたスレッドです",
    "catalogTitleLength" to "カタログに取得するスレッド文の長さです",
    // スレッド画面
    TOSHIAKI_THREAD_DISPLAY_MODE_KEY to "通常表示は時間の順、ツリー表示は引用先の下に返信をまとめます",
    "threadPullToRefresh" to "一覧を引っ張ると更新します",
    "threadFastScroll" to "端のつまみを引いて、速く移動できます",
    "autoScrollPixel" to "オートスクロールで1回に動く量です",
    "autoScrollSpeed" to "オートスクロールで動く間隔です。小さいほど速くなります",
    "threadNg" to "NGに合うレスを隠します。OFFの間は隠さず、登録は残ります",
    "threadHideDefaultNameAndSubject" to "初めから入っている名前と題名を、見出しに出しません",
    "threadHeaderQuoteSimple" to "返信の数を短く出します",
    "threadHeaderSoudaneDisplay" to "そうだねの出し方です。「シンプル」は数字だけで、0件は出しません",
    "threadAdminDeleteShow" to "「通知のみ」は削除された事だけを、「本文表示」は残っている本文も出します。「レス非表示」はレスごと隠します",
    TOSHIAKI_PRIVACY_BLUR_KEY to "プライバシーモードの間に、画像をぼかすかを選びます",
    "threadFontSize" to "レスの本文の文字の大きさです",
    "threadHeaderFontSize" to "レスの見出し（名前・日時など）の文字の大きさです",
    "threadTitleFontSize" to "スレッドの画面（としあき（仮）は返信の画面も）の、タイトルの文字の大きさです",
    "threadPostSpacing" to "レスとレスの間の広さです",
    TOSHIAKI_THREAD_PRESS_HIGHLIGHT_KEY to "レスを押した時に、押した所の色を変えます",
    TOSHIAKI_THREAD_OWN_POST_LINE_KEY to "自分の書き込みと、自分への返信の左に線を引きます",
    "threadThumbSize" to "スレッドの画像のサムネイルの大きさです",
    "threadUpsThumbSize" to "あぷ小などの画像のサムネイルの大きさです",
    "threadUpsThumbMethod" to "あぷ小などの画像のサムネイルを出すかを選びます",
    TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY to "レスを長押しして出るメニューの大きさです",
    "threadExtractSoudaneNum" to "「レス抽出」の「そうだねが多い」に入れる件数です",
    "threadExtractQuoteNum" to "「レス抽出」の「返信が多い」に入れる件数です",
    // 画像ビューア
    "galleryGridViewPortraitClmNum" to "画面が縦の時に、画像一覧に並べる列の数です",
    "galleryGridViewLandscapeClmNum" to "画面が横の時に、画像一覧に並べる列の数です",
    "viewerPreloadMode" to "前後の画像を先に読み込みます。めくるのは速くなりますが、通信量は増えます",
    TOSHIAKI_VIEWER_TAP_TOOLBAR_KEY to "画像を押すと、上下の帯を出したり隠したりします",
    TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY to "動画の再生中に、操作パネルをしばらくすると隠します",
    TOSHIAKI_VIEWER_VIDEO_AUTO_PLAY_KEY to "動画を開くと、押さなくても再生を始めます",
    TOSHIAKI_VIEWER_VIDEO_END_KEY to "「モードの既定」では、としあき（仮）は繰り返し、ふたちゃは止まります",
    // ふたちゃの設定だけにある項目
    FUTACHA_CATALOG_NEW_REPLIES_BADGE_KEY to "カタログに、前に見た時から増えたレスの数を出します",
    FUTACHA_CATALOG_READ_COLOR_KEY to "カタログで、読んだスレッドの色を変えます",
    // 設定の最初の画面
    "watcher" to "「履歴・巡回の使い方」を確認してください",
    "customSearchUriMulti" to "画像の長押しメニューに出す検索先を選びます。$TOSHIAKI_IMAGE_SEARCH_DESCRIPTION",
    "dummyBackupSettingImport" to "保存したファイルから、設定・板一覧・ツールバー・開いているタブ・履歴を戻します",
    "dummyBackupSettingExport" to "設定・板一覧・ツールバー・開いているタブ・履歴をファイルに保存します",
    "dummyBackupKeywordImport" to "保存したファイルから、監視ワードとNGを戻します。登録数が多いほど時間が掛かります",
    "dummyBackupKeywordExport" to "監視ワードとNGをファイルに保存します",
    "ptmtEditor" to "ふたばのCookie「ptmt」を手で書き換えます。ふつうは使いません",
    "更新情報" to "これまでのアップデートを表示します",
    "ライセンス" to "利用中のライブラリを表示します",
    "Twitter" to "元のアプリ「としあき(仮)」の開発者のTwitterを表示します",
    "commonAppVersion" to "現在のアプリ情報を表示します",
    "speech" to "「読み上げ・ずんだもん」を確認してください",
    "aimoge" to "「あいもげ：板の追加・承認・書き込み」を確認してください",
    "privacy" to "画像だけ、または画面全体を暗くして、周りから読みにくくします。スレッドのタイトルを小さく・薄くする、隠す事もできます",
    TOSHIAKI_COOKIE_REACQUIRE_KEY to "書き込めない時などに、ふたばのCookieを消して取り直します。手で入れたptmtは残します",
    TOSHIAKI_AIMOGE_CALENDAR_KEY to "あいもげの板の予定と、開催しているスレッドを表示します",
    TOSHIAKI_AIMOGE_ANNOUNCEMENTS_KEY to "あいもげの運営からのお知らせを新しい順に表示します。開いた時だけ読み込みます",
    "ai" to "「スレ要約・荒らし非表示（AI）」を確認してください",
    "mode" to "ふたちゃ・としあき（仮）・ふたばー風・ふたったー風を切り替えます",
    "updateCheckEnabled" to "起動した時に、新しい版が出ているかを確認します",
    "保存済みスレッド" to "保存したスレッドを一覧で表示します",
    "media" to "「プロンプト・画像編集・動画編集」を確認してください",
    "旧版設定・NGの復元" to "元のアプリの設定とNGのファイル（setting.cfg・keyword.cfg）を読み込みます",
    "@create_app_null" to "ふたちゃの作者の情報を表示します",
    "開発情報" to "ふたちゃの正規の情報のページを開きます",
    "archiveReportEnabled" to "表示したスレッドのURLだけを、過去ログを保存しているサイトへ知らせます。最初はOFFです",
    "archiveReportClear" to "閲覧スレ通知のために端末に残した記録を削除します",
    "archiveReportInfo" to "閲覧スレ通知で送る物と送らない物を表示します",
    ToshiakiAppStateSetting.AppLock.preferenceKey to "「起動ロック・タブの大きさ・スマートウォッチ」を確認してください",
    ToshiakiAppStateSetting.AppIcon.preferenceKey to "ホーム画面に出るアプリのアイコンを選びます"
)

/** The rows a page draws itself, outside its list (ToshiakiSettingsScaffold): page to the row's name and what it does. */
internal val settingsHelpOwnRows: Map<String, List<Pair<String, String>>> = mapOf(
    "design" to listOf(
        "設定画面の文字の大きさ" to com.valoser.futacha.shared.ui.board.settings.SETTINGS_FONT_SCALE_NOTE
    ),
    "control" to listOf(
        "ドロワーの戻るボタンを下に置く（最初はOFF）" to "ドロワーの戻るボタンを、指の届きやすい下に出します",
        "板一覧を下寄せ（最初はOFF）" to com.valoser.futacha.shared.ui.board.boards.BOARDS_FROM_BOTTOM_NOTE
    ),
    "image_search" to listOf(
        "二次元画像類似検索のURL" to "二次元画像類似検索の検索先のURLを変えます。「初期値に戻す」で標準のURLに戻せます"
    ),
    "catalog" to listOf(
        "スクロールバーを表示（最初はOFF）" to "画面の右側に、今の位置を示す細いバーを出します。出ている間は、引いて移動できます"
    ),
    "thread" to listOf(
        "連鎖NG（最初はOFF）" to "NGで隠したレスを引用しているレスも、続けて隠します",
        "スクロールバーを表示（最初はOFF）" to "画面の右側に、今の位置を示す細いバーを出します。出ている間は、引いて移動できます",
        "ダイスの結果の色" to com.valoser.futacha.shared.ui.board.DICE_COLOR_NOTE,
        "開いた時の新着・自分への返信件数（最初はON）" to "スレッドを開いた時に、増えたレスの数と、その中の自分への返信の数を知らせます"
    ),
    "viewer" to listOf(
        "NGレスの画像を画像一覧・ビューアで隠す（最初はOFF）" to "NGで隠したレスの画像を、画像一覧と画像ビューアにも出しません"
    )
)

/** A row a person can press; the notes between them explain themselves on the screen. */
private fun ToshiakiSettingEntry.isASetting(): Boolean = enabled && title.isNotEmpty()

/** What [entry] does, or null when nothing says it (SettingsHelpTest). */
internal fun settingsHelpText(entry: ToshiakiSettingEntry): String? =
    settingsHelpTexts[entry.preferenceKey] ?: entry.route?.let(settingsHelpTexts::get)
        ?: toshiakiBooleanPreferenceSummary(entry.preferenceKey).takeIf { it.isNotEmpty() }

/** What [entry] starts as, in the words the screen shows: one of its choices where it has any. */
internal fun settingsHelpStart(path: String, entry: ToshiakiSettingEntry): String =
    if (entry.summary in toshiakiPreferenceOptions(path, entry)) entry.summary
    else toshiakiPreferenceDisplayValue(entry.preferenceKey, entry.summary)

private fun settingsHelpTitle(path: String, group: String?, entry: ToshiakiSettingEntry): String {
    val options = if (path == "root") emptyList() else toshiakiPreferenceOptions(path, entry)
    val starts = when {
        path == "root" -> ""
        toshiakiIsBooleanPreference(path, entry) -> "（最初は${entry.summary}）"
        options.isNotEmpty() -> "（最初は「${settingsHelpStart(path, entry)}」）"
        else -> ""
    }
    return (if (group == null) "" else "$group → ") + entry.title + starts
}

private fun settingsHelpBody(path: String, entry: ToshiakiSettingEntry): String {
    val options = if (path == "root") emptyList() else toshiakiPreferenceOptions(path, entry)
    val worded = options.filter { option -> option.any { !it.isDigit() } }
    val choices = if (worded.size in 3..9) "<br />選べる値：" + worded.joinToString("／") else ""
    return settingsHelpText(entry).orEmpty() + choices
}

/** The page's rows, or none for a page that explains itself elsewhere in the help. */
private fun settingsHelpPage(path: String): List<Pair<String, String>> =
    if (path == "image_search") settingsHelpOwnRows.getValue(path)
    else toshiakiSettingsGroups(path, modernPresentation = false, includeAppStateEntries = true).flatMap { (group, entries) ->
        entries.filter { it.isASetting() }.map { settingsHelpTitle(path, group, it) to settingsHelpBody(path, it) }
    } + settingsHelpOwnRows[path].orEmpty()

/** The rows only ふたちゃ's settings show: those of its presentation that としあき(仮)'s pages do not have. */
internal fun futachaOnlySettings(): List<Pair<String, ToshiakiSettingEntry>> = SETTINGS_HELP_PATHS.flatMap { path ->
    val here = toshiakiSettingsGroups(path, modernPresentation = false, includeAppStateEntries = true)
        .flatMap { it.second }.map { it.preferenceKey }.toSet()
    toshiakiSettingsGroups(path, modernPresentation = true, includeAppStateEntries = false)
        .flatMap { it.second }.filter { it.preferenceKey !in here && it.isASetting() }.map { path to it }
}

/** The pages of [toshiakiRootSettingsGroups] whose rows are listed here. */
internal val SETTINGS_HELP_PATHS = listOf("design", "control", "storage", "background", "network", "image_search", "catalog", "thread", "viewer")

internal fun settingsHelpSections(): List<Pair<String, List<Pair<String, String>>>> =
    toshiakiRootSettingsGroups("", includeAppStateEntries = true).flatMap { (group, entries) ->
        val (pages, rows) = entries.filter { it.isASetting() }.partition { it.route in SETTINGS_HELP_PATHS }
        pages.map { it.title to settingsHelpPage(checkNotNull(it.route)) } +
            listOf(group to rows.map { settingsHelpTitle("root", null, it) to settingsHelpBody("root", it) }).filter { it.second.isNotEmpty() }
    } + ("ふたちゃの設定だけにある項目" to futachaOnlySettings().map { (path, entry) -> settingsHelpTitle(path, null, entry) to settingsHelpBody(path, entry) })

internal fun settingsHelpHtmlSection(): String = buildString {
    append("<label for=\"setting\" class=\"index\">設定画面</label>")
    append("<input type=\"checkbox\" id=\"setting\" class=\"on-off\" />")
    append("<div class=\"explain\">")
    settingsHelpSections().forEachIndexed { index, (page, rows) ->
        if (index > 0) append("<hr />")
        append("<p class=\"midashi\">$page</p>")
        rows.forEach { (title, body) -> append("<p class=\"title\">$title</p><p class=\"explain\">${body.replace("\n", "<br />")}</p>") }
    }
    append("</div>")
}
