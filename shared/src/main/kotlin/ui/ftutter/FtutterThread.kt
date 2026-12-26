package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.toggleableState
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import com.valoser.futacha.shared.ui.board.aimogeSpoilerAt
import com.valoser.futacha.shared.ui.board.toggleAimogeSpoiler
import com.valoser.futacha.shared.ui.board.withAimogeDecorations
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.classic.ClassicHeaderExtractionKind
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.futaber.futaberArchivedThread
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.ui.futaber.asFutaberEngine
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import androidx.compose.runtime.DontMemoize
import com.valoser.futacha.shared.util.StateRef

/** 開いたスレッド。題名・サムネはカタログの値（取得後は本文から決め直す）。 */
internal data class FtutterThreadRef(
    val boardId: String,
    val threadId: String,
    val title: String,
    val thumbnailUrl: String = "",
    val catalogReplyCount: Int = 0
)

private val FTUTTER_UPLOADER_FILE = Regex("(fu\\p{Nd}{7,}|f\\p{Nd}{6,})\\.(jpg|jpeg|png|webp|gif)")

/** 原作どおり、2chan のスレッドURLならアプリ内で開く。 */
internal fun ftutterIsThreadUrl(url: String): Boolean =
    url.startsWith("http") && url.contains(".2chan.net/") && url.contains("/res/") && url.substringBefore('?').endsWith(".htm") ||
        com.valoser.futacha.shared.site.aimogeLinkTargetOf(url) is com.valoser.futacha.shared.site.AimogeLinkTarget.Thread

/**
 * メール欄のタップ：http で始まればそのURL、`fu1234567.jpg` のような あぷ・あぷ小 のファイル名なら、その画像のURL。
 * それ以外は null（何もしない）。
 */
internal fun ftutterMailTarget(mail: String): String? {
    val text = mail.trim()
    if (text.startsWith("http")) return text
    if (!text.startsWith("f")) return null
    val match = FTUTTER_UPLOADER_FILE.findAll(text).lastOrNull() ?: return null
    val name = match.value
    val dir = if (name.startsWith("fu")) "up2" else "up"
    return "https://dec.2chan.net/$dir/src/$name"
}

/** ポップアップ1枚。[items]は（レスのNo., 深さ）：並びの位置で持つと、レスが減った後に別のレスが出る。 */
internal data class FtutterPopupLayer(
    val items: List<Pair<String, Int>>,
    val highlight: String? = null,
    /** タップした所の上端（ルート座標px）。ポップアップの下端をそこへ合わせる。null は上詰め。 */
    val anchorTop: Float? = null,
    /** 隠したレス（削除）も出す（置換行のタップ、メニューの「削除されたレス」）。 */
    val forceShow: Boolean = false,
    /** 返信数の一覧：原作は上部のバーのすぐ下に出す（M1）。 */
    val pinTop: Boolean = false
)

/** レスの描画に要るスレッド全体の情報。 */
// 中身は読み取り専用（作り直す時は新しいもの）。同じものなら行の描き直しを省けるようにする（監査L3）。
@androidx.compose.runtime.Immutable
internal class FtutterThreadContext(
    val posts: List<Post>,
    val replies: Map<String, List<Int>>,
    val idCounts: Map<String, FtutterIdCount>,
    val selfIds: Set<String>,
    val settings: FtutterThreadSettings,
    val design: FtutterDesignSettings,
    val query: String,
    val hidden: FtutterHidden = FtutterHidden(),
    /** M14：このスレで送ったそうだねの数（応答の新しい数）。見出しに出し、もう押せなくする。 */
    val soudaneSent: Map<String, Int> = emptyMap(),
    /** 自分へのレスの行に淡い色を敷く（拡張機能、may 1447424787）。 */
    val replyToSelfTint: Boolean = false
)

/** レスに対する操作（本体とポップアップで共通）。 */
internal class FtutterPostActions(
    val onPostTap: (index: Int, anchorTop: Float) -> Unit,
    val onPostLongPress: (index: Int) -> Unit,
    val onRepliesTap: (index: Int, anchorTop: Float) -> Unit,
    val onIdTap: (index: Int, anchorTop: Float) -> Unit,
    val onIdLongPress: (index: Int) -> Unit,
    val onQuoteTap: (index: Int, line: String, anchorTop: Float) -> Unit,
    val onUrlTap: (String) -> Unit,
    val onImageTap: (index: Int) -> Unit,
    val onHiddenTap: (index: Int, anchorTop: Float) -> Unit,
    /** 画像の長押し（拡張「画像の長押しメニュー」がONの時だけ何かする）。 */
    val onImageLongPress: (index: Int) -> Unit = {},
    /** 画像の長押しが何かする時（読み上げに長押しを出すかどうか）。 */
    val imageLongPressOn: Boolean = false,
    val onInlineImageTap: (index: Int, url: String) -> Unit = { _, _ -> },
    /** 手動で読み込んだあぷ小の URL（スレ単位。行が画面外へ出て作り直されても読み込み済みのまま。L24）。 */
    val apuLoaded: MutableSet<String> = androidx.compose.runtime.mutableStateSetOf()
)

/**
 * スレ画面より長く生きる、送信と過去ログ取得の受け皿（再監査M3）。スレ画面はスレッドごとに作り直す（監査A2）ので、
 * 画面のスコープで送るとタブを切り替えた時に取り消され、そうだね・del・削除・過去ログ取得の結果が出なかった。
 * アプリのスコープで最後まで送り、送信中の印と取れた過去ログはスレッドごとに残す（戻った画面が拾う）。
 */
@androidx.compose.runtime.Stable
internal class FtutterThreadActions(val scope: com.valoser.futacha.shared.ui.LastingWork) {
    private val busy = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    private val archivedPages = androidx.compose.runtime.mutableStateMapOf<String, com.valoser.futacha.shared.ui.board.thread.ArchivedThreadCopy>()
    // 状態の Map は入れた順を持たないので、捨てる順は別に持つ（L133）。
    private val archiveOrder = ArrayDeque<String>()

    /** Which answer about each thread is the newest one: the thread's screen and 「タブを全て更新」 load the same threads. */
    val answers = FtutterThreadAnswers()

    fun isBusy(key: String): Boolean = busy[key] == true

    /** [key]の処理が進行中なら何もせず false を返す（呼び出し側が断ったことを知らせる。L16）。 */
    fun run(key: String, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit): Boolean {
        if (busy[key] == true) return false
        busy[key] = true
        scope.launch {
            try { block() } finally { busy.remove(key) }
        }
        return true
    }

    fun archived(thread: String): com.valoser.futacha.shared.ui.board.thread.ArchivedThreadCopy? = archivedPages[thread]

    private val missingArchives = androidx.compose.runtime.mutableStateSetOf<String>()

    // 過去ログのどこかが答えなかったスレッド。「無い」とは言わず、帯でそう伝える。次に聞く時に消す。
    private val silentArchives = androidx.compose.runtime.mutableStateSetOf<String>()

    fun archiveSilent(thread: String): Boolean = thread in silentArchives

    fun markArchiveSilent(thread: String, silent: Boolean) {
        if (!silent) silentArchives.remove(thread) else {
            if (silentArchives.size >= 64) silentArchives.clear()
            silentArchives.add(thread)
        }
    }

    /** 過去ログを探したが見つからなかったスレッド（帯でそのことを伝える）。 */
    fun archiveMissing(thread: String): Boolean = thread in missingArchives

    fun markArchiveMissing(thread: String) {
        if (missingArchives.size >= 64) missingArchives.clear()
        missingArchives.add(thread)
    }

    fun putArchived(thread: String, page: com.valoser.futacha.shared.ui.board.thread.ArchivedThreadCopy) {
        archivedPages.remove(thread)
        archiveOrder.remove(thread)
        while (archiveOrder.size >= FTUTTER_HELD_ARCHIVES) archivedPages.remove(archiveOrder.removeFirst())
        archivedPages[thread] = page
        archiveOrder.addLast(thread)
        missingArchives.remove(thread)
    }
}

private const val FTUTTER_HELD_ARCHIVES = 8

internal const val FTUTTER_REMOTE_BUSY_NOTICE = "別の送信が終わってからもう一度お試しください"

internal const val FTUTTER_REMOTE_BUSY_REPORT_NG_NOTICE = "送信中のため、delとNGの登録は行いませんでした。別の送信が終わってからもう一度お試しください"

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FtutterThreadScreen(
    board: BoardSummary,
    ref: FtutterThreadRef,
    repository: BoardRepository,
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp?,
    preferences: Map<String, String>,
    design: FtutterDesignSettings,
    history: ThreadHistoryEntry?,
    selfIds: Set<String>,
    storedReadCount: Int?,
    savePreference: (String, String) -> Unit,
    onReadCount: (Int) -> Unit,
    onPageLoaded: (List<Post>) -> Unit,
    onLivePageConfirmed: () -> Unit,
    onSavePosition: (index: Int, offset: Int, postId: String?, total: Int) -> Unit,
    onOpenThreadUrl: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    onNotice: (String) -> Unit,
    onOpenDrawer: () -> Unit = {},
    /** 取得が404・410だった（落ちた）。履歴の印に使う。 */
    onFallen: () -> Unit = {},
    tabOnTop: Boolean = false,
    tabStrip: @Composable () -> Unit = {},
    /** このモードのNG（`compat.ftutter.NGList`）と、その保存。 */
    ngRules: List<FtutterNgRule> = emptyList(),
    boards: List<BoardSummary> = emptyList(),
    /** 保存できた時だけ true（上限を超えて断った時は、呼ばれた側が理由を出す）。 */
    onSaveNgRules: FtutterNgEdit = { _, _ -> },
    /** 手動のマーク（No.）。自分の書き込みと同じく扱う（原作の marked==1）。 */
    manualMarks: Set<String> = emptySet(),
    onToggleMark: (postId: String, marked: Boolean) -> Unit = { _, _ -> },
    deleteKey: String = "",
    /** 書き込み（[quote]は引用文。null は引用なし）。 */
    onReply: (quote: String?) -> Unit = {},
    /** 書き込みに成功した時などに外から取り直させる。 */
    refreshSignal: Int = 0,
    /** 折れ線ジェスチャーの設定と、タブや板をまたぐ操作（前へ・次へ・タブを閉じる・ドロワーなど）。 */
    gesture: FtutterGestureSettings = FtutterGestureSettings(enabled = false),
    onAppGesture: (FtutterGestureAction) -> Unit = {},
    /** 「ジェスチャーの操作を選ぶ」から選んだ時（実行できなければ理由を知らせる。L17）。 */
    onAppMenuGesture: (FtutterGestureAction) -> Unit = onAppGesture,
    /** ジェスチャーがOFFの時の左右スワイプ（隣のタブへ）。 */
    onSwipeTab: ((forward: Boolean) -> Unit)? = null,
    /** ツールバー編集を開く（並びの保存はアプリ側）。 */
    onEditToolbar: () -> Unit = {},
    /** 画像の保存の道具（無ければ保存のボタンは何もしない）。 */
    mediaTools: FtutterMediaSaveTools? = null,
    onSearchImage: (String) -> Unit = {},
    /** M60：ビューアの検索で足した検索先で検索する。 */
    onSearchImageWith: (String, FtutterViewerSearchEngine) -> Unit = { url, _ -> onSearchImage(url) },
    onSaveThread: (ThreadPage) -> Unit = {},
    /** そうだねを送れた時（統計）。 */
    onSoudaneSent: () -> Unit = {},
    /** 拡張機能（既定はすべてOFF＝原作どおり）。 */
    extensions: FtutterExtensions = FtutterExtensions(),
    /** 拡張「共通のNGを使う」：共有のNGワード・NGネーム等（OFFなら空）。 */
    commonNgWords: List<String> = emptyList(),
    commonNgHeaders: List<String> = emptyList(),
    /** 拡張「画像の長押しメニュー」：似た画像を隠すための共有の画像NG（OFFなら空）と、その照合に使うストア。 */
    phashRules: List<com.valoser.futacha.shared.classic.ClassicNgRule> = emptyList(),
    phashThreshold: Int = com.valoser.futacha.shared.classic.ClassicImagePhash.DEFAULT_THRESHOLD,
    compatStore: com.valoser.futacha.shared.classic.ClassicStore? = null,
    onRegisterImageNg: (imageUrl: String, postId: String) -> Unit = { _, _ -> },
    /** 拡張「MHTで保存」。 */
    onSaveMht: (ThreadPage) -> Unit = {},
    /** 拡張「AIの要約・荒らし非表示」がONの時だけ渡す（共有のAIスイッチを読む）。 */
    aiStateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    /** 送信と過去ログ取得をこの画面より長く続ける受け皿（無ければこの画面のスコープで作る）。 */
    threadActions: FtutterThreadActions? = null,
    initialPage: ThreadPage? = null,
    refreshOnOpen: Boolean = true,
    /** Show the first post instead of the saved place (the extension 「スレッドを先頭から開く」, on an opening from the catalog, history or a link). */
    startAtTop: Boolean = false,
    onPageSnapshot: (ThreadPage) -> Unit = {},
    deviceCopy: FtutterDeviceCopy? = null,
    historyStateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    reportedPostNgRules: List<com.valoser.futacha.shared.classic.ClassicNgRule> = emptyList(),
    openingTracker: com.valoser.futacha.shared.ui.board.thread.ThreadOpeningSummaryTracker? = null,
    onReadBoundary: (Int, String) -> Unit = { _, _ -> },
    confirmedFallen: Boolean = ftutterHistoryIsFallen(history),
    /** Settings of one OK, written together; the tests that change none leave it. */
    savePreferencesTogether: FtutterSaveTogether = { values, onSaved -> values.forEach { (key, value) -> savePreference(key, value) }; onSaved() }
) {
    val colors = LocalFtutterColors.current
    val settings = remember(preferences) { parseFtutterThreadSettings(preferences) }
    val toolbar = remember(preferences) { parseFtutterThreadToolbar(preferences) }
    val metrics = remember(preferences) { parseFtutterThreadToolbarMetrics(preferences) }
    val scope = rememberCoroutineScope()
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val remoteActions = threadActions ?: remember(lastingWork) { FtutterThreadActions(lastingWork) }
    val actionKey = "${board.id}/${ref.threadId}"
    val clipboard = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    val openUrl = rememberFtutterUrlLauncher()

    // Keep the held body as the refresh baseline (and offline fallback), but
    // never let stale history suppress the required fetch below.
    val threadLoad = remember(board.id, ref.threadId) {
        FtutterThreadLoadState(
            pageInitial = initialPage,
            fallenInitial = confirmedFallen,
            readThroughInitial = storedReadCount ?: 0,
        )
    }
    val page by threadLoad.pageState
    val liveConfirmed by threadLoad.liveConfirmedState
    var loading by threadLoad.loadingState
    val errorText by threadLoad.errorTextState
    // 原作の形の更新の失敗：本文を消して「！」だけを出す（読み上げにはこの理由を渡す）。
    val fallen by threadLoad.fallenState
    LaunchedEffect(confirmedFallen) {
        if (confirmedFallen) threadLoad.showKnownFallen()
    }
    val archived by threadLoad.archivedState
    val archiveBusy = remoteActions.isBusy("$actionKey:archive")
    var refreshTick by threadLoad.refreshTickState
    // Set by the auto-scroll's reload so the あいもげ repository can hold it back; Futaba ignores it.
    val nextReloadAutomatic = remember(board.id, ref.threadId) { booleanArrayOf(false) }
    val threadSheets = remember(board.id, ref.threadId) { FtutterThreadSheetState() }
    var filter by threadSheets.filterState
    var searching by threadSheets.searchingState
    // 「ここまで読んだ」の件数。開いた時の記録で決め、保存する時（更新・戻る）だけ動かす（スクロール中は動かさない）。
    // 数はサイトの数え方（あいもげは消えたレスも数える）で持ち、並びの中の位置は、レスが変わるたびにここで出す（消えたレスが
    // あると、前の並びで出した位置は別のレスを指す）。
    var readThrough by threadLoad.readThroughState
    var restored by threadLoad.restoredState
    var highlight by threadSheets.highlightState
    val layers = remember(board.id, ref.threadId) { mutableStateListOf<FtutterPopupLayer>() }
    // The post (by number) whose ID was long-pressed: a position would point at another post once the list changed
    // (re-audit L26).
    var idMenu by threadSheets.idMenuState
    val listState = remember(board.id, ref.threadId) { LazyListState() }

    val localOpeningTracker = remember(board.id, ref.threadId) {
        com.valoser.futacha.shared.ui.board.thread.ThreadOpeningSummaryTracker(storedReadCount,
            history?.lastViewedSnapshot?.lastPostId?.takeIf { history.lastViewedSnapshot.postCount == storedReadCount })
    }
    val visitTracker = openingTracker ?: localOpeningTracker
    val loadedPosts = page?.posts.orEmpty()
    val readCount = remember(loadedPosts, readThrough) { ftutterPostsReadFromSite(loadedPosts, readThrough) }
    val ngChain = remember(preferences) { preferences.ftutterBool(FtutterKeys.NG_CHAIN, false) }
    val matcher = remember(ngRules, board.url) { FtutterNgMatcher(ngRules, board.url) }
    // 拡張：共通のNG・画像NG（似た画像）・AIの荒らし非表示は、このモードのNGと同じく「NG」として隠す。
    val tabKeyForNg = remember(board, ref.threadId) { com.valoser.futacha.shared.classic.futaber.futaberCompatTabKey(board, ref.threadId) }
    var pictures by threadSheets.picturesState
    val pictureInput = com.valoser.futacha.shared.classic.PictureNgInput(loadedPosts, phashRules, phashThreshold)
    LaunchedEffect(pictureInput, httpClient, compatStore) {
        val current = page
        val snapshotPosts = if (current == null || phashRules.isEmpty()) emptyList() else
            kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { current.toCompatThreadSnapshot(tabKeyForNg, 0).posts }
        com.valoser.futacha.shared.ui.toshiaki.judgeCompatPictures(httpClient, compatStore, snapshotPosts, phashRules, phashThreshold,
            madeFrom = pictureInput.posts) { pictures = it }
    }
    val aiHolder = com.valoser.futacha.shared.ui.futaber.rememberFutaberThreadAiHolder(board.id, ref.threadId)
    val reportedPrepared = remember(reportedPostNgRules, tabKeyForNg, board) {
        com.valoser.futacha.shared.ui.futaber.futaberNgPrepare(emptyList(), emptyList(), reportedPostNgRules,
            tabKeyForNg, com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey(board))
    }
    val hiddenByAi = if (aiStateStore != null) aiHolder.hidden else emptySet()
    // 検索語は、打ち終わってから少し後に効かせる（ふたちゃ・ふたばー風と同じ待ち時間。空にした時はすぐ）。
    val appliedQuery = com.valoser.futacha.shared.ui.futaber.rememberFutaberDebouncedQuery(filter.query)
    val appliedFilter = remember(filter, appliedQuery) { if (filter.query == appliedQuery) filter else filter.copy(query = appliedQuery) }
    // NG（正規表現を含む）・削除の連鎖・行の組み立て・検索は、メインスレッドの外で行う。レスごとのNGの照合はレスとNGが
    // 変わった時だけやり直し、画像NG・AIの結果が少しずつ届く時・検索語や既読が変わる時は、その結果に足すだけにする。
    val work = remember(board.id, ref.threadId) { FtutterThreadWork() }
    val viewInput = FtutterViewInput(
        posts = com.valoser.futacha.shared.ui.SameInstance(loadedPosts), settings = settings, filter = appliedFilter, readCount = readCount,
        matcher = matcher, commonWords = commonNgWords, commonHeaders = commonNgHeaders, reported = reportedPrepared,
        hiddenByPicture = pictures?.hidden.orEmpty(), hiddenByAi = hiddenByAi, ngChain = ngChain
    )
    val madeView by androidx.compose.runtime.produceState<FtutterMadeView?>(null, viewInput) {
        val job = kotlinx.coroutines.currentCoroutineContext()
        value = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { work.view(viewInput) { job.ensureActive() } }
    }
    val view = madeView?.view
    // The rows are of the page on the screen (a search word or the AI's answer may still be on its way into them).
    val viewOfPage = madeView?.input?.posts == viewInput.posts
    // 読み上げが、読む直前に1件ずつ聞く：今のレスと今のNGで、そのレスを見せているか（見せていれば今の中身）。
    val shownNow by rememberUpdatedState<suspend (String) -> Post?> { postId ->
        // A picture not judged in time, or that cannot be, keeps its post from being read.
        val decided = com.valoser.futacha.shared.classic.awaitMayLeaveTheScreen(postId, { pictures },
            { com.valoser.futacha.shared.classic.PictureNgInput(page?.posts.orEmpty(), phashRules, phashThreshold) })
        page?.posts?.takeIf { decided }?.let { all ->
            val job = kotlinx.coroutines.currentCoroutineContext()
            val byPicture = pictures?.hidden.orEmpty()
            val byAi = if (aiStateStore != null) aiHolder.hidden else emptySet()
            kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
                val extra = byPicture + byAi + work.reportedIds(all, reportedPrepared) { job.ensureActive() }
                val hiddenNow = work.hiddenNow(all, settings, matcher, commonNgWords, commonNgHeaders, extra, ngChain) { job.ensureActive() }
                val at = all.indexOfFirst { it.id == postId }
                all.getOrNull(at)?.takeUnless { hiddenNow.isHidden(at) }
            }
        }
    }
    val hidden = view?.hidden ?: FtutterHidden()
    val rows = view?.rows.orEmpty()
    // 行（の中のレスの番号）と読むレスは、同じ組み立ての結果から取る（再監査M4）。取り直しや過去ログでレスが減った直後は、
    // 行の組み立てが追いつくまで古い行が残るので、新しいレスの並びで読むと番号が外れて落ちた（戻る・スワイプ・読み上げ）。
    val posts = view?.posts ?: loadedPosts
    com.valoser.futacha.shared.ui.board.thread.ThreadStatusObservationEffect(
        historyStateStore, board.id, board.url, ref.threadId, if (archived) null else page,
        live = liveConfirmed && !archived, gone = fallen
    )
    com.valoser.futacha.shared.ui.board.thread.ThreadOpeningSummaryEffect(
        tabKeyForNg, storedReadCount, loadedPosts, selfIds,
        hiddenIds = loadedPosts.indices.filter { hidden.isHidden(it) }.mapTo(mutableSetOf()) { loadedPosts[it].id },
        enabled = FtutterExtension.OPEN_SUMMARY in extensions,
        live = (liveConfirmed || (initialPage != null && !refreshOnOpen)) && !loading && !archived && !fallen && viewOfPage,
        truncated = page?.let { it.isTruncated || !it.quoteReferencesComplete } == true, onNotice = onNotice, openingTracker = visitTracker
    )
    com.valoser.futacha.shared.ui.board.thread.ThreadViewedObservationEffect(
        historyStateStore, board.id, ref.threadId, page,
        live = (liveConfirmed || (initialPage != null && !refreshOnOpen)) && !loading && !archived && !fallen &&
            // 読んだ記録は、その本文の行が画面の並びになってから付ける。
            viewOfPage
    )
    // The popups hold positions in the list: kept while new posts are only added at the end, closed when the list was
    // replaced by another (an archive, a shorter page), where the same positions are other posts (re-audit L26).
    var popupPosts by threadSheets.popupPostsState
    LaunchedEffect(posts) {
        val before = popupPosts
        if (before != null && layers.isNotEmpty() && !ftutterPostsOnlyGrew(before, posts)) layers.clear()
        popupPosts = posts
    }
    // 照合に時間がかかりすぎて使わなかったNGの正規表現は、一度だけ知らせる（設定のNGの一覧にも出る）。
    var slowNgNoticed by remember(matcher) { mutableStateOf(emptySet<FtutterNgRule>()) }
    LaunchedEffect(view?.slowNgRules) {
        val fresh = view?.slowNgRules.orEmpty().filter { it !in slowNgNoticed }
        if (fresh.isNotEmpty()) {
            slowNgNoticed = slowNgNoticed + fresh
            ftutterSlowNgNotice(fresh)?.let(onNotice)
        }
    }
    // 自分の書き込みと手動のマークは、どちらも原作の marked==1（左の線・「自分のレス」・書込の絞り込み）。
    val markedIds = remember(selfIds, manualMarks) { selfIds + manualMarks }
    // 返信の対応とIDの件数は、レスが変わった時だけ作る（検索語では作り直さない）。
    val replyIndex = remember(posts) { ftutterReplyIndex(posts) }
    val idCounts = remember(posts) { ftutterIdCounts(posts) }
    val soudaneSent = remember(ref.threadId) { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    val soudaneSnapshot = soudaneSent.toMap()
    val replyTint = FtutterExtension.REPLY_TO_SELF_TINT in extensions
    val context = remember(posts, replyIndex, idCounts, markedIds, settings, design, appliedQuery, hidden, soudaneSnapshot, replyTint) {
        FtutterThreadContext(
            posts = posts,
            replies = replyIndex,
            idCounts = idCounts,
            selfIds = markedIds,
            settings = settings,
            design = design,
            query = appliedQuery,
            hidden = hidden,
            soudaneSent = soudaneSnapshot,
            replyToSelfTint = replyTint
        )
    }

    // 読み位置と既読を保存する（原作の storeKKE：更新・戻る・タブの切替の時だけ）。
    val currentRows by rememberUpdatedState(rows)
    val currentPosts by rememberUpdatedState(posts)
    val currentFilter by rememberUpdatedState(appliedFilter)
    fun lastSeenPostIndex(): Int? {
        val info = listState.layoutInfo
        val bottom = info.viewportEndOffset
        val rowsSeen = ftutterLastSeenRow(
            info.visibleItemsInfo.map { Triple(it.index, it.offset, it.size) }, bottom
        )
        // 抽出（人気・画像・検索）で絞っている時は、末尾まで見ても全部を読んだことにしない。
        val unfiltered = currentFilter == FtutterThreadFilter()
        return ftutterLastSeenPostIndex(currentRows, rowsSeen, if (unfiltered) currentPosts.size else 0)
    }
    fun saveViewport() {
        val all = currentPosts
        if (all.isEmpty() || !restored) return
        val first = listState.firstVisibleItemIndex
        val row = currentRows.getOrNull(first)
        // A read marker is its own row. Giving it the next post's identity restored that post
        // instead of the marker, with the marker's unrelated pixel offset.
        val postIndex = (row as? FtutterRow.PostRow)?.index ?: (row as? FtutterRow.HiddenRow)?.index
        onSavePosition(first, listState.firstVisibleItemScrollOffset, postIndex?.let { all.getOrNull(it)?.id }, all.size)
    }
    fun storePosition() {
        val all = currentPosts
        if (all.isEmpty() || !restored) return
        saveViewport()
        lastSeenPostIndex()?.let { seen ->
            val seenThrough = ftutterSitePostsRead(all, seen + 1)
            val next = ftutterReadCountAfter(readThrough, seenThrough)
            if (next != readThrough) readThrough = next
            onReadCount(next)
            // Stored in the same numbering as the read count, which is what the boundary is looked up with.
            if (next == seenThrough) all.getOrNull(seen)?.id?.let { onReadBoundary(next, it) }
        }
    }
    val storeOnLeave by rememberUpdatedState { storePosition() }
    val saveSettledViewport by rememberUpdatedState { saveViewport() }
    LaunchedEffect(restored) {
        if (!restored) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }.collectLatest {
            kotlinx.coroutines.delay(500)
            // Persist the viewport without moving the existing "ここまで読んだ" marker on every scroll.
            saveSettledViewport()
        }
    }
    com.valoser.futacha.shared.ui.toshiaki.ToshiakiForegroundLifecycleEffect { foreground ->
        if (!foreground) storeOnLeave()
    }
    DisposableEffect(ref.threadId) { onDispose { storeOnLeave() } }

    val searchJumpState = com.valoser.futacha.shared.ui.board.LocalThreadSearchJumpState.current
    val initialRefreshSignal = remember(board.id, ref.threadId) { refreshSignal }
    FtutterThreadLoadEffect(
        threadLoad = threadLoad,
        board = board,
        extensions = extensions,
        history = history,
        initialRefreshSignal = initialRefreshSignal,
        nextReloadAutomatic = nextReloadAutomatic,
        onFallen = onFallen,
        onLivePageConfirmed = onLivePageConfirmed,
        onNotice = onNotice,
        onPageLoaded = onPageLoaded,
        onPageSnapshot = onPageSnapshot,
        deviceCopy = deviceCopy,
        ref = ref,
        refreshOnOpen = refreshOnOpen,
        refreshSignal = refreshSignal,
        repository = repository,
        remoteActions = remoteActions,
        answerKey = actionKey,
        searchJumpState = searchJumpState,
        selfIds = selfIds,
        settings = settings,
        storedReadCount = storedReadCount,
        visitTracker = visitTracker,
        posts = posts,
    )

    // 開いた時の位置：前回の読み位置（レス番号で探し、無ければ行の番号）。拡張「スレッドを先頭から開く」で開いた時は先頭。
    LaunchedEffect(ref.threadId, rows) {
        if (restored || rows.isEmpty() || posts.isEmpty()) return@LaunchedEffect
        val history = if (startAtTop) null else history
        val postId = history?.lastReadPostId
        val target = postId?.let { id ->
            val index = posts.indexOfFirst { it.id == id }
            rows.indexOfFirst { (it as? FtutterRow.PostRow)?.index == index || (it as? FtutterRow.HiddenRow)?.index == index }
                .takeIf { index >= 0 && it >= 0 }
        } ?: (history?.lastReadItemIndex ?: 0).coerceIn(0, rows.lastIndex)
        // Before the worker supplies rows the list contains only the keyed end band. LazyColumn
        // keeps that key at the viewport when rows arrive unless we explicitly restore zero too.
        // Wait until the actual list contains these rows, rather than scrolling its old end band.
        val offset = history?.lastReadItemOffset?.coerceAtLeast(0) ?: 0
        val laidOut = kotlinx.coroutines.withTimeoutOrNull(FTUTTER_RESTORE_WAIT_MILLIS) {
            androidx.compose.runtime.snapshotFlow { listState.layoutInfo.totalItemsCount }
                .first { it >= rows.size + 1 }
        }
        if (laidOut != null) {
            com.valoser.futacha.shared.util.scrollUnlessHeld { listState.scrollToItem(target, offset) }
        } else {
            // The list is not on screen (another page is over it): the position is asked of its next layout, and the
            // saving of the reading position starts now instead of waiting for ever (audit C4).
            listState.requestScrollToItem(target, offset)
        }
        restored = true
    }

    fun jumpAndHighlight(index: Int) {
        val row = rows.indexOfFirst { (it as? FtutterRow.PostRow)?.index == index || (it as? FtutterRow.HiddenRow)?.index == index }
        if (row < 0) return
        val shownId = posts.getOrNull(index)?.id
        scope.launch {
            com.valoser.futacha.shared.util.scrollUnlessHeld { listState.scrollToItem(row) }
            // Each jump is a show of its own: a second jump to the same post keeps its full second.
            highlight = shownId
            val show = threadSheets.highlightState.shows
            kotlinx.coroutines.delay(1_000)
            threadSheets.highlightState.endShow(show)
        }
    }
    com.valoser.futacha.shared.ui.board.thread.ThreadSearchJumpEffect(
        threadUrl = { ftutterThreadUrl(board, ref.threadId) },
        rows = rows,
        ready = { !loading && viewOfPage && (restored || rows.isEmpty()) },
        onUnavailable = { onNotice(com.valoser.futacha.shared.ui.board.thread.THREAD_SEARCH_JUMP_UNAVAILABLE) },
        matchesPost = { request, row ->
            val ordinal = when (row) {
                is FtutterRow.PostRow -> row.index
                is FtutterRow.HiddenRow -> row.index
                else -> -1
            }
            posts.getOrNull(ordinal)?.let(request::matchesPost) == true
        },
        onJump = { listState.requestScrollToItem(it) }
    )
    fun refresh(fromBottom: Boolean) {
        // 下へ引っ張る更新は、既読を最後まで進めてから取る（原作の saveKokomadeLast）。抽出で絞っている時の下端は、最後のレスまで
        // 見たことにならない（[lastSeenPostIndex]と同じ）。
        if (fromBottom && posts.isNotEmpty() && currentFilter == FtutterThreadFilter()) {
            readThrough = ftutterReadCountAfter(readThrough, ftutterSitePostsRead(posts, posts.size))
            onReadCount(readThrough)
        }
        storePosition()
        refreshTick++
    }
    fun pushLayer(layer: FtutterPopupLayer) {
        if (layer.items.isNotEmpty()) layers.add(layer)
    }
    // A popup worked out off the main thread: only the last one asked for opens, and none over a list that was replaced
    // since (the popups open then were closed for the same reason).
    val popupOpening = remember(board.id, ref.threadId) { com.valoser.futacha.shared.ui.board.boards.LatestOnlyLoad() }
    fun pushLater(asked: List<Post>, make: suspend () -> FtutterPopupLayer?) {
        popupOpening.start(scope, load = { kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { make() } }) { layer ->
            if (layer != null && ftutterPostsOnlyGrew(asked, currentPosts)) pushLayer(layer)
        }
    }
    val selfIndexes = remember(posts, markedIds) { posts.indices.filter { posts[it].id in markedIds } }
    // 長押ししたレスはNo.で持ち、表示のたびに今の位置を引く（監査M3：位置で持つと、更新でレスが減った・途中に入った時に
    // 落ちる、または別のレスを指していた）。メニューから開くダイアログは、選んだ時のレスそのものを持つ。
    var menuPost by threadSheets.menuPostState
    // 画像一覧・ビューア（スレッドの上に全画面で重ねる）。ビューアを一覧から開いた時は、閉じると一覧へ戻る。
    var galleryOpen by threadSheets.galleryOpenState
    var viewer by threadSheets.viewerState
    // The list of pictures for the viewer is made off the main thread; a newer tap cancels the older one, so the
    // viewer never opens late on the picture tapped first.
    val viewerOpening = remember { com.valoser.futacha.shared.ui.board.boards.LatestOnlyLoad() }
    val mediaSettings = remember(preferences) { parseFtutterMediaSettings(preferences) }
    val mediaHiddenIds = remember(posts, hidden) {
        hidden.ngIncludingChained.mapNotNullTo(HashSet()) { posts.getOrNull(it)?.id }
    }
    val currentMediaHiddenIds by rememberUpdatedState(mediaHiddenIds)
    val galleryMemo = remember(board.id, ref.threadId) {
        com.valoser.futacha.shared.ui.OffMainMemo<List<Any?>, List<com.valoser.futacha.shared.classic.ClassicPostSnapshot>?>()
    }
    var ngDraft by threadSheets.ngDraftState
    var ngKindFor by threadSheets.ngKindForState
    var copyFor by threadSheets.copyForState
    var chooseQuoteFor by threadSheets.chooseQuoteForState
    var delConfirm by threadSheets.delConfirmState
    var deleteFor by threadSheets.deleteForState
    var reorderMenu by threadSheets.reorderMenuState
    val postMenu = remember(preferences) { parseFtutterPostMenu(preferences) }
    // そうだね・del・削除は、ふたちゃと共有の通信（requireWritableThreadBoard・repository）で送る。
    // 送信は画面より長く続ける（再監査M3）。結果の知らせはアプリ側、取り直しは開いている画面だけ。
    val currentRefresh by rememberUpdatedState { refreshTick++ }
    fun runRemote(label: String, success: String, refreshAfter: Boolean, resultMessage: () -> String = { success },
        busyMessage: String = FTUTTER_REMOTE_BUSY_NOTICE, failureMessage: (Throwable) -> String? = { null },
        @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) {
        // 別の送信の途中に押した時は、送らなかったことを知らせる（L16。以前は何も起きず知らせも無かった）。
        val started = remoteActions.run("$actionKey:remote") {
            val result = com.valoser.futacha.shared.ui.board.thread.performThreadAction {
                com.valoser.futacha.shared.ui.board.thread.requireWritableThreadBoard(board.url)
                block()
            }
            when (result) {
                is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Success -> {
                    // 空の知らせは出さない（M41：原作はそうだねの成功を知らせず、見出しの数だけが変わる）。
                    resultMessage().takeIf { it.isNotEmpty() }?.let(onNotice)
                    if (refreshAfter) { val _ = currentRefresh() }
                }
                is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Failure ->
                    // M87：原作の形の知らせ（サーバーの返事など）がある時はそれ。空の返事は何も出さない。
                    failureMessage(result.error).let { custom ->
                        if (custom == null) onNotice(com.valoser.futacha.shared.ui.board.thread.buildThreadActionFailureMessage(label, result.error))
                        else if (custom.isNotEmpty()) onNotice(custom)
                    }
            }
        }
        if (!started) onNotice(busyMessage)
    }
    fun sendDel(post: Post, alsoNg: Boolean) {
        var outcome = ""
        // M87：原作はdelの結果をサーバーの返事のまま出す。NGにも登録する拡張は今までの文（両方の結果を言うため）。
        if (!alsoNg) {
            runRemote("delに失敗しました", "", refreshAfter = false, resultMessage = { outcome },
                failureMessage = { ftutterRemoteFailureNotice(it) }) {
                outcome = ftutterRemoteSuccessNotice(
                    repository.requestDeletionResponse(board.url, ref.threadId, post.id, com.valoser.futacha.shared.ui.board.thread.DEFAULT_DEL_REASON_CODE))
            }
            return
        }
        runRemote("delに失敗しました", "", refreshAfter = false, resultMessage = { outcome },
            busyMessage = FTUTTER_REMOTE_BUSY_REPORT_NG_NOTICE) {
            outcome = com.valoser.futacha.shared.ui.board.sendReportAndOptionalNg(true,
                send = { repository.requestDeletion(board.url, ref.threadId, post.id, com.valoser.futacha.shared.ui.board.thread.DEFAULT_DEL_REASON_CODE) },
                registerNg = {
                    com.valoser.futacha.shared.ui.board.registerReportedThreadPostNg(
                        compatStore ?: error("設定の保存先を利用できません"), board, ref.threadId, post.id)
                })
        }
    }
    // 拡張「画像の長押しメニュー」：長押しした画像のレス。
    var imageMenuFor by threadSheets.imageMenuForState
    val imageMenuOn by rememberUpdatedState(FtutterExtension.IMAGE_MENU in extensions)
    val showMyself: (Float?) -> Unit = { anchor ->
        pushLayer(FtutterPopupLayer(ftutterPopupItems(posts, selfIndexes), anchorTop = anchor, forceShow = true))
    }
    /** Opens the viewer on [post]'s picture at [url] (null: its own first one). Worked out off the main thread. */
    fun openPicture(tappedPosts: List<Post>, post: Post, url: String?) {
        val excludeDeleted = mediaSettings.excludeDeleted
        val connectAll = mediaSettings.connectAll
        viewerOpening.start(scope, load = {
            kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
                val media = ftutterMediaPosts(tappedPosts, excludeDeleted, keepPostId = post.id, onlyPostId = if (connectAll) null else post.id)
                ftutterPictureOf(media, post.id, url)?.let { FtutterOpenedMedia(media, it, keepPostId = post.id) }
            }
        }) { opened -> if (opened != null && opened.start.postNo !in currentMediaHiddenIds) viewer = opened }
    }
    val apuLoaded = remember(board.id, ref.threadId) { androidx.compose.runtime.mutableStateSetOf<String>() }
    // The actions are kept until the posts change: a link opens a thread through the newest composition's step.
    val latestOnOpenThreadUrl by rememberUpdatedState(onOpenThreadUrl)
    val actions = remember(posts, context, mediaSettings, mediaHiddenIds, apuLoaded) {
        FtutterPostActions(
            apuLoaded = apuLoaded,
            onPostTap = { index, anchor ->
                posts.getOrNull(index)?.let { tapped ->
                    pushLater(posts) {
                        ftutterConversationOfPost(posts, tapped.id).takeIf { it.size >= 2 }?.let { FtutterPopupLayer(it, highlight = tapped.id, anchorTop = anchor) }
                    }
                }
            },
            onPostLongPress = { index -> menuPost = posts.getOrNull(index)?.id },
            onRepliesTap = { index, anchor ->
                pushLayer(FtutterPopupLayer(ftutterPopupItems(posts, context.replies[posts[index].id].orEmpty()), anchorTop = anchor, pinTop = true))
            },
            onIdTap = { index, anchor ->
                val identity = context.idCounts[posts[index].id]
                if (identity != null) {
                    // 原作：IPのタップはレス0からの一覧で、押したレスへは送らない（M3）。
                    val fromTop = identity.kind == ClassicHeaderExtractionKind.IP
                    pushLayer(FtutterPopupLayer(
                        ftutterPopupItems(posts, posts.indices.filter { context.idCounts[posts[it].id]?.let { id -> id.kind == identity.kind && id.id == identity.id } == true }),
                        highlight = if (fromTop) null else posts[index].id, anchorTop = anchor
                    ))
                }
            },
            onIdLongPress = { index -> idMenu = posts.getOrNull(index)?.id },
            onQuoteTap = { index, line, anchor ->
                pushLater(posts) {
                    val targets = if (line.trim() == ">....") ftutterQuoteTargets(posts, index) else ftutterQuoteLineTargets(posts, index, line)
                    FtutterPopupLayer(ftutterPopupItems(posts, targets), anchorTop = anchor)
                }
            },
            onUrlTap = { url -> if (ftutterIsThreadUrl(url)) latestOnOpenThreadUrl(url) else openUrl(url) },
            onImageTap = { index ->
                // 「スレ内の画像を全て繋げて表示する」（既定ON）なら全画像、OFFならそのレスだけ。削除レスの画像は除くが、開いた画像は残す。
                // 全レスの変換は解析用のスレッドで行う（再監査M23：長いスレではタップのたびにメインで止まった）。
                val post = posts.getOrNull(index)
                if (post != null) {
                    openPicture(posts, post, null)
                }
            },
            onHiddenTap = { index, anchor -> pushLayer(FtutterPopupLayer(ftutterPopupItems(posts, listOf(index)), anchorTop = anchor, forceShow = true)) },
            onImageLongPress = { index -> if (imageMenuOn) imageMenuFor = posts.getOrNull(index)?.id },
            imageLongPressOn = imageMenuOn,
            onInlineImageTap = { index, url ->
                val post = posts.getOrNull(index)
                if (post != null) openPicture(posts, post, url)
            }
        )
    }

    // ---- 拡張：読み上げ・オートスクロール・AI ----
    val speechRuntime = com.valoser.futacha.shared.audio.LocalSpeechRuntime.current
    val platformContext = coil3.compose.LocalPlatformContext.current
    val liveSpeechSettings = rememberUpdatedState(com.valoser.futacha.shared.audio.speechSettingsFromPreferences(preferences))
    val reader = remember(board.id, ref.threadId) {
        com.valoser.futacha.shared.ui.futaber.FutaberReadAloud(scope, {
            com.valoser.futacha.shared.audio.createTextSpeaker(platformContext, speechRuntime).asFutaberEngine { liveSpeechSettings.value }
        })
    }
    DisposableEffect(reader) { onDispose { reader.dispose() } }
    com.valoser.futacha.shared.ui.futaber.FutaberReadAloudAppLockEffect(reader)
    LaunchedEffect(FtutterExtension.READ_ALOUD in extensions) { if (FtutterExtension.READ_ALOUD !in extensions) reader.stop() }
    reader.message?.let { message -> LaunchedEffect(message) { onNotice(message); reader.clearMessage() } }
    var autoScrolling by threadSheets.autoScrollingState
    LaunchedEffect(FtutterExtension.AUTO_SCROLL in extensions) { if (FtutterExtension.AUTO_SCROLL !in extensions) autoScrolling = false }
    val (autoScrollPixel, autoScrollInterval) = remember(preferences) { ftutterAutoScrollSettings(preferences) }
    fun startReading() {
        val listed = ftutterListedPostIndexes(rows)
        val readPosts = listed.mapNotNull { posts.getOrNull(it) }
        reader.start(readPosts, ftutterListedBefore(rows, listState.firstVisibleItemIndex), shownNow = { shownNow(it) }) { postId ->
            val row = currentRows.indexOfFirst { (it as? FtutterRow.PostRow)?.let { shown -> currentPosts.getOrNull(shown.index)?.id } == postId }
            if (row >= 0) listState.animateScrollToItem(row)
        }
    }
    // Play from the media session with nothing paused starts as the menu's 読み上げ does (from the first visible post).
    com.valoser.futacha.shared.ui.futaber.FutaberReadAloudMediaControlEffect(reader, ref.title, board.name, com.valoser.futacha.shared.audio.readAloudThreadUrl(board.url, ref.threadId)) {
        if (!reader.isReading && FtutterExtension.READ_ALOUD in extensions) { autoScrolling = false; startReading() }
    }

    // 画面の中で済む操作はここで、タブや板をまたぐ操作はアプリへ（原作 SurePage の割り当て先）。
    fun handleGesture(action: FtutterGestureAction, fromMenu: Boolean = false) {
        when (action) {
            FtutterGestureAction.TOP -> scope.launch { listState.scrollToItem(0) }
            FtutterGestureAction.BOTTOM -> scope.launch { listState.scrollToItem((rows.size + 1).coerceAtLeast(0)) }
            FtutterGestureAction.REFRESH -> refresh(fromBottom = false)
            FtutterGestureAction.EDIT -> onReply(null)
            FtutterGestureAction.SEARCH -> searching = true
            FtutterGestureAction.TREE -> savePreference(FtutterKeys.IS_TREE, (!settings.isTree).toString())
            FtutterGestureAction.POPULAR -> filter = filter.copy(popular = !filter.popular)
            FtutterGestureAction.IMAGES -> filter = filter.copy(imagesOnly = !filter.imagesOnly)
            FtutterGestureAction.NONE -> Unit
            else -> { storePosition(); if (fromMenu) onAppMenuGesture(action) else onAppGesture(action) }
        }
    }
    BackHandler(enabled = layers.isNotEmpty()) { layers.removeLastOrNull() }
    BackHandler(enabled = layers.isEmpty() && searching) { searching = false; filter = filter.copy(query = "") }
    BackHandler(enabled = layers.isEmpty() && !searching) { storePosition(); onBack() }

    // H8：原作はスレの題名（カタログの題名の全文）と「板名 (返信の数)」の2行。
    val title = remember(posts, ref.title, history?.title) {
        ftutterThreadTitle(history?.title?.takeIf { it.isNotBlank() } ?: ref.title, posts.firstOrNull())
    }
    val subtitle = ftutterThreadSubtitle(board.name, posts.size)
    val endBand = ftutterEndBand(page?.expiresAtLabel, fallen, archived,
        archiveMissing = remoteActions.archiveMissing(actionKey) && !remoteActions.isBusy("$actionKey:archive"),
        archiveSilent = remoteActions.archiveSilent(actionKey))
    val canFetchArchive = fallen && !archived && httpClient != null
    // 過去ログは画面より長く取り続け、取れたものはスレッドごとに残す（再監査M3）。開いている画面（戻ってきた画面を含む）が拾う。
    fun fetchArchive() {
        val client = httpClient ?: return
        remoteActions.run("$actionKey:archive") {
            remoteActions.markArchiveSilent(actionKey, silent = false)
            when (val got = futaberArchivedThread(client, repository, ref.threadId, board.url, ftutterArchiveJson)) {
                is com.valoser.futacha.shared.ui.futaber.ArchivedThreadAnswer.Found -> remoteActions.putArchived(actionKey,
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { got.copy.with { it.ftutterRelinked(checkCancelled = { ensureActive() }) } })
                com.valoser.futacha.shared.ui.futaber.ArchivedThreadAnswer.None -> remoteActions.markArchiveMissing(actionKey)
                // 答えなかった所がある：無いとは言わず、次に落ちたと分かった時（更新）にもう一度聞く。
                com.valoser.futacha.shared.ui.futaber.ArchivedThreadAnswer.Unreached -> remoteActions.markArchiveSilent(actionKey, silent = true)
            }
        }
    }
    val heldArchive = remoteActions.archived(actionKey)
    // ユーザー指示（2026-11-12）：他モードと同じく、落ちたと分かったら過去ログを自動で1回取りに行く（原作はボタンだけ。ボタンは外した）。
    val goneAnswers by threadLoad.goneAnswersState
    LaunchedEffect(canFetchArchive, heldArchive, goneAnswers) {
        if (canFetchArchive && heldArchive == null && threadLoad.takeArchiveAsk(known = remoteActions.archiveMissing(actionKey))) fetchArchive()
    }
    val latestOnPageLoaded by androidx.compose.runtime.rememberUpdatedState(onPageLoaded)
    LaunchedEffect(heldArchive, fallen) {
        // 重ねる間に更新が生きた本文を出したら、過去ログは出さない（出すのは落ちている間だけ）。
        while (heldArchive != null && threadLoad.wantsArchive()) {
            // 画面にあるレスは、過去ログに無くても残す。
            val visible = page
            val shown = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { heldArchive.over(visible, visibleIsLocalCopy = false) }
            if (!threadLoad.showArchive(visible, shown)) continue
            latestOnPageLoaded(shown.posts)
            break
        }
    }

    // 拡張：AIの要約・荒らし非表示（共有のAIスイッチがONの時だけ動く）。
    if (aiStateStore != null) {
        val hiddenByRules = madeView?.takeIf { it.input.copy(filter = viewInput.filter, readCount = viewInput.readCount, hiddenByAi = hiddenByAi) == viewInput }?.view?.hiddenByRules
        val withheld = remember(hiddenByRules, pictures, pictureInput, ngChain) {
            com.valoser.futacha.shared.classic.WithheldFromAi.of(hiddenByRules, pictures, pictureInput, ngChain)
        }
        val aiOrdered = remember(rows, posts) { ftutterListedPostIndexes(rows).mapNotNull { posts.getOrNull(it)?.id } }
        val aiKeys = remember(rows, posts) { ftutterAiItemKeys(rows, posts) }
        com.valoser.futacha.shared.ui.futaber.FutaberThreadAiByIds(
            aiHolder, aiStateStore, page, tabKeyForNg, title, markedIds, listState, aiOrdered, aiKeys,
            // Read by an AI only while the rows were made from the posts, the rules and the pictures of now.
            withheld = withheld
        )
    }
    // 拡張：オートスクロール（他モードと同じ処理。ポップアップ・画像の表示中は進めない）。
    com.valoser.futacha.shared.ui.futaber.FutaberAutoScrollEffect(
        active = autoScrolling && layers.isEmpty() && !galleryOpen && viewer == null,
        pixel = autoScrollPixel,
        intervalMillis = autoScrollInterval,
        isDead = fallen || archived,
        listState = listState,
        onReload = { nextReloadAutomatic[0] = true; refreshTick++ },
        onStop = { autoScrolling = false }
    )

    FtutterThreadBody(
        actionKey = actionKey,
        actions = actions,
        aiHolder = aiHolder,
        aiStateStore = aiStateStore,
        archiveBusy = archiveBusy,
        threadSheets = threadSheets,
        board = board,
        clipboard = clipboard,
        colors = colors,
        context = context,
        design = design,
        endBand = endBand,
        threadLoad = threadLoad,
        extensions = extensions,
        galleryMemo = galleryMemo,
        gesture = gesture,
        handleGestureFn = { action, fromMenu -> handleGesture(action, fromMenu) },
        hidden = hidden,
        jumpAndHighlight = { jumpAndHighlight(it) },
        layers = layers,
        listState = listState,
        mediaHiddenIds = mediaHiddenIds,
        mediaSettings = mediaSettings,
        mediaTools = mediaTools,
        metrics = metrics,
        onBack = onBack,
        onEditToolbar = onEditToolbar,
        onNotice = onNotice,
        onOpenDrawer = onOpenDrawer,
        onOpenSettings = onOpenSettings,
        onReply = onReply,
        onSaveMht = onSaveMht,
        onSaveThread = onSaveThread,
        onSearchImage = onSearchImage,
        onSearchImageWith = onSearchImageWith,
        onSwipeTab = onSwipeTab,
        openUrl = openUrl,
        posts = posts,
        preferences = preferences,
        pushLayer = { pushLayer(it) },
        reader = reader,
        ref = ref,
        refreshFn = { refresh(it) },
        remoteActions = remoteActions,
        rows = rows,
        savePreference = savePreference,
        savePreferencesTogether = savePreferencesTogether,
        scope = scope,
        selfIndexes = selfIndexes,
        settings = settings,
        showMyself = showMyself,
        startReading = { startReading() },
        storePosition = { storePosition() },
        subtitle = subtitle,
        tabOnTop = tabOnTop,
        tabStrip = tabStrip,
        title = title,
        toolbar = toolbar,
    )

    idMenu?.let { postId ->
        val index = ftutterIndexOfPost(posts, postId)
        val id = context.idCounts[posts.getOrNull(index)?.id]?.id
        if (id == null) {
            idMenu = null
        } else {
            FutachaAppLockAwareWindow { AlertDialog(
                onDismissRequest = { idMenu = null },
                // 原作は見出しに「ID:」「IP:」を残す（M4）。
                title = { Text(context.idCounts[posts[index].id]?.display ?: id) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("コピー", modifier = Modifier.fillMaxWidth().clickable {
                            idMenu = null
                            clipboard.setText(id) { onNotice("$id\nをコピーしました") }
                        }.padding(vertical = 12.dp).testTag("ftutter-id-copy"))
                        Text("NG", modifier = Modifier.fillMaxWidth().clickable {
                            idMenu = null
                            ngDraft = FtutterNgRule(ftutterPosterIdentity(posts[index])?.display.orEmpty(), FtutterNgType.ID.stored, ita = FtutterNgBoard(board.name, board.url))
                        }.padding(vertical = 12.dp).testTag("ftutter-id-ng"))
                    }
                },
                confirmButton = {}
            ) }
        }
    }

    // ---- レスの長押しメニューと、そこから開くダイアログ ----
    FtutterThreadPostMenuHost(
        board = board,
        threadSheets = threadSheets,
        context = context,
        extensions = extensions,
        manualMarks = manualMarks,
        onReply = onReply,
        onSoudaneSent = onSoudaneSent,
        onToggleMark = onToggleMark,
        postMenu = postMenu,
        posts = posts,
        ref = ref,
        repository = repository,
        runRemoteFn = { label, success, refreshAfter, resultMessage, busyMessage, failureMessage, block -> runRemote(label, success, refreshAfter, resultMessage, busyMessage, failureMessage, block) },
        sendDelFn = { post, alsoNg -> sendDel(post, alsoNg) },
        soudaneSent = soudaneSent,
    )
    if (reorderMenu) {
        FtutterOrderEditorHost(FtutterOrderEditorKind.POST_MENU, preferences, savePreferencesTogether, onClose = { reorderMenu = false })
    }
    chooseQuoteFor?.let { post ->
        val candidates = buildList {
            addAll(ftutterPosterIdentities(post).map { it.display })
            post.imageUrl?.substringBefore('?')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let(::add)
            addAll(com.valoser.futacha.shared.parser.messageHtmlToLines(postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN)).filter { it.isNotBlank() })
        }
        FtutterChooseQuoteDialog(candidates, onDismiss = { chooseQuoteFor = null }) { quote ->
            chooseQuoteFor = null
            onReply(quote)
        }
    }
    imageMenuFor?.let { postId ->
        val post = posts.getOrNull(ftutterIndexOfPost(posts, postId))
        val imageUrl = post?.let { it.imageUrl?.takeIf(String::isNotBlank) ?: it.thumbnailUrl?.takeIf(String::isNotBlank) }
        if (post == null || imageUrl == null) {
            LaunchedEffect(postId) { imageMenuFor = null }
        } else {
            FutachaAppLockAwareWindow { AlertDialog(
                onDismissRequest = { imageMenuFor = null },
                title = { Text("No.${post.id} の画像") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        TextButton(onClick = { imageMenuFor = null; onSearchImage(imageUrl) }, modifier = Modifier.testTag("ftutter-image-menu-search")) {
                            Text("画像検索")
                        }
                        TextButton(onClick = { imageMenuFor = null; onRegisterImageNg(imageUrl, post.id) }, modifier = Modifier.testTag("ftutter-image-menu-ng")) {
                            Text("画像NGに登録")
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { imageMenuFor = null }) { Text("キャンセル") } },
                modifier = Modifier.testTag("ftutter-image-menu")
            ) }
        }
    }
    delConfirm?.let { post ->
        com.valoser.futacha.shared.ui.board.ReportPostConfirmation(
            postNo = post.id, offerNg = FtutterExtension.REPORT_NG in extensions,
            onDismiss = { delConfirm = null }
        ) { alsoNg ->
            delConfirm = null
            sendDel(post, alsoNg)
        }
    }
    deleteFor?.let { post ->
        FtutterDeletePostDialog(deleteKey, onDismiss = { deleteFor = null }) { key, imageOnly ->
            deleteFor = null
            var answer = ""
            runRemote("削除に失敗しました", "削除しました", refreshAfter = true,
                resultMessage = { ftutterRemoteSuccessNotice(answer) },
                failureMessage = { ftutterRemoteFailureNotice(it) }) {
                answer = repository.deleteByUserResponse(board.url, ref.threadId, post.id, key, imageOnly)
            }
        }
    }
    copyFor?.let { post ->
        val values = ftutterCopyValues(
            post.mail, post.id, ftutterPosterIdentities(post).map { it.kind.name to it.display },
            post.imageUrl?.substringBefore('?')?.substringAfterLast('/'),
            com.valoser.futacha.shared.parser.messageHtmlToPlainText(postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN))
        )
        FtutterCopyDialog(values, onDismiss = { copyFor = null }) { value ->
            copyFor = null
            clipboard.setText(value) { onNotice("$value\nをコピーしました") }
        }
    }
    ngKindFor?.let { post ->
        FtutterChoiceDialog(null, listOf("NGワード", "NGID・IP"), onDismiss = { ngKindFor = null }) { choice ->
            ngKindFor = null
            val ngBoard = FtutterNgBoard(board.name, board.url)
            ngDraft = if (choice == 0) {
                FtutterNgRule(ftutterNgWordText(post), FtutterNgType.WORD.stored, ita = ngBoard)
            } else {
                FtutterNgRule(ftutterPosterIdentity(post)?.display.orEmpty(), FtutterNgType.ID.stored, ita = ngBoard)
            }
        }
    }
    ngDraft?.let { draft ->
        FtutterNgDialog(
            initial = draft,
            boards = boards,
            existing = ngRules,
            onDismiss = { ngDraft = null },
            onRejected = onNotice,
            onSave = { rule ->
                ngDraft = null
                onSaveNgRules({ it + rule }, null)
            }
        )
    }
}

/** 長押しメニューの上に出すレスは押せない（文字の選択だけ）。 */
internal val FTUTTER_INERT_ACTIONS = FtutterPostActions(
    onPostTap = { _, _ -> }, onPostLongPress = {}, onRepliesTap = { _, _ -> }, onIdTap = { _, _ -> }, onIdLongPress = {},
    onQuoteTap = { _, _, _ -> }, onUrlTap = {}, onImageTap = {}, onHiddenTap = { _, _ -> }
)

/** メニューの上のレスは、検索語の強調をしない。 */
internal fun FtutterThreadContext.copyForMenu() = FtutterThreadContext(posts, replies, idCounts, selfIds, settings, design, "", hidden, soudaneSent, replyToSelfTint)

private val ftutterArchiveJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

internal fun ftutterThreadUrl(board: BoardSummary, threadId: String): String =
    com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl(board, threadId)

/** 原作の落ちた帯の字の色（M23、画面で測った値）。 */
internal val FTUTTER_FALLEN_TEXT = Color(0xFFF44336)

/** 「ここまで読んだ」・末尾の帯（原作 KokomadeCard：上下の区切り線と高さ25の帯）。 */
@Composable
internal fun FtutterBandCard(text: String, background: Color, content: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalFtutterColors.current
    Column(modifier.fillMaxWidth()) {
        HorizontalDivider(color = colors.outline)
        Box(
            Modifier.fillMaxWidth().height(25.dp).background(background).clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) { Text(text, color = content, fontSize = 13.sp, maxLines = 1) }
        HorizontalDivider(color = colors.outline)
    }
}

/** 隠したレスの置換行「N  削除」「N  NG」。タップでそのレスだけを隠さずに出す。 */
@Composable
internal fun FtutterHiddenRowView(index: Int, depth: Int, design: FtutterDesignSettings, isNg: Boolean = false, shownNumber: Int = index, onTap: (Float) -> Unit) {
    val colors = LocalFtutterColors.current
    var top by remember { mutableFloatStateOf(0f) }
    Column(
        Modifier.fillMaxWidth()
            .onGloballyPositioned { top = it.boundsInRoot().top }
            .clickable { onTap(top) }
            .padding(start = ftutterIndentDp(depth).dp)
            .testTag("ftutter-hidden-post")
    ) {
        HorizontalDivider(color = colors.outline)
        Text(if (isNg) "$shownNumber  NG" else "$shownNumber  削除", color = colors.headerText, fontSize = design.resuHeaderFontSize.sp, modifier = Modifier.padding(5.dp))
        HorizontalDivider(color = colors.outline)
    }
}

/**
 * TalkBack only (owner 2026-12-09): the picture's tap and long press, beside its unchanged gesture (no ripple or haptics).
 * A stop of its own, as a clickable would be: inside the post's merged row its actions were the post's.
 */
internal fun Modifier.ftutterImageSemantics(onTap: () -> Unit, onLongPress: (() -> Unit)?): Modifier = semantics(mergeDescendants = true) {
    role = Role.Button
    onClick(label = "画像を開く") { onTap(); true }
    if (onLongPress != null) onLongClick(label = "画像の操作を開く") { onLongPress(); true }
}

internal enum class FtutterThreadMenuItem { DELETED, NG, MINE, TOOLBAR_EDIT, PRIVACY, SAVE, COPY_URL, BROWSER, READ_ALOUD, AUTO_SCROLL, MHT }

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FtutterThreadToolbar(
    entries: List<FtutterToolbarEntry<FtutterThreadTool>>,
    metrics: FtutterToolbarMetrics,
    settings: FtutterThreadSettings,
    filter: FtutterThreadFilter,
    deletedCount: Int,
    ngCount: Int,
    selfCount: Int,
    extensions: FtutterExtensions,
    reading: Boolean,
    autoScrolling: Boolean,
    onGesture: (FtutterGestureAction) -> Unit,
    onTool: (FtutterThreadTool) -> Unit,
    onImagePostsLongPress: () -> Unit,
    onMenu: (FtutterThreadMenuItem) -> Unit
) {
    val colors = LocalFtutterColors.current
    FtutterBottomToolbar(
        entries = entries,
        metrics = metrics,
        isSpace = { it == FtutterThreadTool.SPACE },
        isOrder = { false },
        modifier = Modifier.testTag("ftutter-thread-toolbar")
    ) { tool, _ ->
        if (tool == FtutterThreadTool.MENU) {
            var open by remember { mutableStateOf(false) }
            var gestureMenu by remember { mutableStateOf(false) }
            if (gestureMenu) FtutterGestureActionDialog(true, { gestureMenu = false }, onGesture)
            Box {
                IconButton(onClick = { open = true }, modifier = Modifier.testTag("ftutter-thread-tool-menu")) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "メニュー", tint = colors.onToolBar)
                }
                // 原作のスレッドのメニュー（H9）：削除されたレス／NG／自分のレス（ある時だけ）、ツールバー編集／プライバシー／
                // スレを保存／URLをコピー／ブラウザで開く。こちらの項目（書き込む・画像一覧・ジェスチャー・拡張）は「その他の機能」へ。
                val counts: @Composable () -> Unit = {
                    if (deletedCount > 0) DropdownMenuItem(
                        text = { Text("削除されたレス ($deletedCount)") },
                        onClick = { open = false; onMenu(FtutterThreadMenuItem.DELETED) },
                        modifier = Modifier.testTag("ftutter-thread-menu-deleted")
                    )
                    if (ngCount > 0) DropdownMenuItem(
                        text = { Text("NG ($ngCount)") },
                        onClick = { open = false; onMenu(FtutterThreadMenuItem.NG) },
                        modifier = Modifier.testTag("ftutter-thread-menu-ng")
                    )
                    if (selfCount > 0) DropdownMenuItem(
                        text = { Text("自分のレス ($selfCount)") },
                        onClick = { open = false; onMenu(FtutterThreadMenuItem.MINE) }
                    )
                }
                val ownTools: @Composable () -> Unit = {
                    DropdownMenuItem(text = { Text("書き込む") }, onClick = { open = false; onTool(FtutterThreadTool.REPLY) },
                        modifier = Modifier.testTag("ftutter-thread-menu-reply"))
                    DropdownMenuItem(text = { Text("画像一覧") }, onClick = { open = false; onTool(FtutterThreadTool.GALLERY) },
                        modifier = Modifier.testTag("ftutter-thread-menu-gallery"))
                    DropdownMenuItem(text = { Text("ジェスチャーの操作を選ぶ") }, onClick = { open = false; gestureMenu = true },
                        modifier = Modifier.testTag("ftutter-thread-menu-gesture-actions"))
                }
                val originals: @Composable () -> Unit = {
                    DropdownMenuItem(text = { Text("ツールバー編集") }, onClick = { open = false; onMenu(FtutterThreadMenuItem.TOOLBAR_EDIT) })
                    DropdownMenuItem(
                        text = { Text("プライバシー") },
                        leadingIcon = { Checkbox(checked = settings.isPrivacy, onCheckedChange = null) },
                        modifier = Modifier.semantics { toggleableState = androidx.compose.ui.state.ToggleableState(settings.isPrivacy) },
                        onClick = { open = false; onMenu(FtutterThreadMenuItem.PRIVACY) }
                    )
                    DropdownMenuItem(text = { Text("スレを保存") }, onClick = { open = false; onMenu(FtutterThreadMenuItem.SAVE) })
                    DropdownMenuItem(
                        text = { Text("URLをコピー") },
                        onClick = { open = false; onMenu(FtutterThreadMenuItem.COPY_URL) },
                        modifier = Modifier.testTag("ftutter-thread-menu-copy-url")
                    )
                    DropdownMenuItem(text = { Text("ブラウザで開く") }, onClick = { open = false; onMenu(FtutterThreadMenuItem.BROWSER) })
                }
                // 拡張機能（ONの時だけ）。
                val extensionItems: @Composable () -> Unit = {
                    if (FtutterExtension.MHT in extensions) DropdownMenuItem(
                        text = { Text("MHTで保存") },
                        onClick = { open = false; onMenu(FtutterThreadMenuItem.MHT) },
                        modifier = Modifier.testTag("ftutter-thread-menu-mht")
                    )
                    if (FtutterExtension.READ_ALOUD in extensions) DropdownMenuItem(
                        text = { Text(if (reading) "読み上げを停止" else "読み上げ") },
                        onClick = { open = false; onMenu(FtutterThreadMenuItem.READ_ALOUD) },
                        modifier = Modifier.testTag("ftutter-thread-menu-read-aloud")
                    )
                    if (FtutterExtension.AUTO_SCROLL in extensions) DropdownMenuItem(
                        text = { Text(if (autoScrolling) "オートスクロールを停止" else "オートスクロール") },
                        onClick = { open = false; onMenu(FtutterThreadMenuItem.AUTO_SCROLL) },
                        modifier = Modifier.testTag("ftutter-thread-menu-auto-scroll")
                    )
                }
                FtutterFoldedMenu(
                    expanded = open, onDismiss = { open = false }, tag = "ftutter-thread-menu", hasExtras = true,
                    original = { counts(); originals() },
                    extras = { ownTools(); extensionItems() }
                )
            }
        } else {
            val active = when (tool) {
                FtutterThreadTool.TREE -> settings.isTree
                FtutterThreadTool.POPULAR -> filter.popular
                FtutterThreadTool.IMAGE_POSTS -> filter.imagesOnly
                FtutterThreadTool.TAB -> settings.showTab
                FtutterThreadTool.PRIVACY -> settings.isPrivacy
                else -> false
            }
            val icon = ftutterThreadToolIcon(tool, active)
            Box(
                Modifier.size(40.dp)
                    .combinedClickable(
                        onClick = { onTool(tool) },
                        role = androidx.compose.ui.semantics.Role.Button,
                        onClickLabel = if (tool == FtutterThreadTool.IMAGE_POSTS) "画像レスを抽出" else tool.label,
                        onLongClickLabel = if (tool == FtutterThreadTool.IMAGE_POSTS) "画像一覧を開く" else null,
                        onLongClick = if (tool == FtutterThreadTool.IMAGE_POSTS) onImagePostsLongPress else null
                    )
                    .testTag("ftutter-thread-tool-${tool.stored}"),
                contentAlignment = Alignment.Center
            ) {
                FtutterToggleIcon(icon, contentDescription = tool.label, active = active)
            }
        }
    }
}

/** What the body of a post looks like without the search: its text, whether it is shortened, its colour set. */
internal data class FtutterBodyKey(val html: String, val shorten: Boolean, val deleted: Boolean, val colors: FtutterColors)

/** The bodies built lately (lines and coloured text), kept across rows leaving and coming back (re-audit L29). */
internal object FtutterBodyCache {
    private const val MAX = 400
    private val entries = LinkedHashMap<FtutterBodyKey, Pair<List<String>, androidx.compose.ui.text.AnnotatedString>>()
    // Used now: moved to the end, so the limit drops the ones not seen for longest.
    fun get(key: FtutterBodyKey) = entries.remove(key)?.also { entries[key] = it }
    fun put(key: FtutterBodyKey, value: Pair<List<String>, androidx.compose.ui.text.AnnotatedString>) {
        entries[key] = value
        if (entries.size > MAX) entries.remove(entries.keys.first())
    }
}

/** M10：GIF・WebM・MP4のサムネイルに原作と同じ▶の印。 */
@Composable
internal fun androidx.compose.foundation.layout.BoxScope.FtutterMovingMark(post: Post) {
    if (!ftutterIsMovingImage(post.imageUrl)) return
    Box(
        Modifier.align(Alignment.Center).size(36.dp)
            .background(Color.Black.copy(alpha = 0.55f), androidx.compose.foundation.shape.CircleShape)
            .testTag("ftutter-moving-mark"),
        contentAlignment = Alignment.Center
    ) { Text("▶", color = Color.White, fontSize = 16.sp) }
}

/** How long opening waits for the list to show its rows before it leaves the position to the next layout (audit C4). */
internal const val FTUTTER_RESTORE_WAIT_MILLIS = 3_000L

/** The longest the sending scrim covers the screen (audit C5). */
internal const val FTUTTER_REMOTE_SCRIM_MAX_MILLIS = 15_000L

internal fun ftutterRemoteScrimShown(busy: Boolean, expired: Boolean): Boolean = busy && !expired

/** レスの行の地：押した時の色が先、次に自分へのレスの淡い色（拡張機能）。 */
internal fun ftutterPostBackground(
    highlighted: Boolean, mark: FtutterPostMark, replyToSelfTint: Boolean, highlight: Color, henshin: Color
): Color = when {
    highlighted -> highlight.copy(alpha = 0.2f)
    replyToSelfTint && mark == FtutterPostMark.REPLY_TO_SELF -> henshin.copy(alpha = 0.14f)
    else -> Color.Transparent
}
