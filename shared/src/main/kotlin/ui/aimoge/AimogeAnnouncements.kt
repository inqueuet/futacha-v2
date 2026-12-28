package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.network.aimoge.fetchAimogeAnnouncements
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.InAppThreadLinks
import com.valoser.futacha.shared.ui.board.BodyLink
import com.valoser.futacha.shared.ui.board.BodyLinkTouches
import com.valoser.futacha.shared.ui.board.rememberBodyLinks
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Instant

// ---- The data (GET /announcements, no sign-in) ----

@Serializable
internal data class AimogeAnnouncementsDto(val announcements: List<AimogeAnnouncementDto> = emptyList())

@Serializable
internal data class AimogeAnnouncementDto(
    val id: Long = 0,
    val title: String = "",
    val bodyMarkdown: String = "",
    val level: String = "",
    val isPinned: Boolean = false,
    val authorSignature: String? = null,
    val publishedAt: String? = null
)

/** How much an announcement matters; a level this version does not know is an ordinary one. */
internal enum class AimogeAnnouncementLevel(val wire: String, val label: String?) {
    NORMAL("normal", null), IMPORTANT("important", "重要"), EMERGENCY("emergency", "緊急")
}

internal data class AimogeAnnouncement(
    val id: Long,
    val title: String,
    val body: AimogeAnnouncementText,
    val level: AimogeAnnouncementLevel,
    val pinned: Boolean,
    val author: String?,
    val publishedAt: Instant?
) {
    /** 「緊急・固定」 and the like; empty for an ordinary one. */
    val marks: String get() = listOfNotNull(level.label, "固定".takeIf { pinned }).joinToString("・")
}

/** A page as the site gave it: [items], and whether there may be more after it (as many rows as were asked for). */
internal data class AimogeAnnouncementPage(val items: List<AimogeAnnouncement>, val received: Int)

private val aimogeAnnouncementsJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; explicitNulls = false }

internal fun parseAimogeAnnouncements(json: String): AimogeAnnouncementPage {
    val rows = aimogeAnnouncementsJson.decodeFromString(AimogeAnnouncementsDto.serializer(), json).announcements
    return AimogeAnnouncementPage(
        items = rows.map { row ->
            AimogeAnnouncement(
                id = row.id,
                title = row.title.trim().ifEmpty { "(無題)" },
                body = aimogeAnnouncementText(row.bodyMarkdown),
                level = AimogeAnnouncementLevel.entries.firstOrNull { it.wire == row.level } ?: AimogeAnnouncementLevel.NORMAL,
                pinned = row.isPinned,
                author = row.authorSignature?.trim()?.takeIf { it.isNotEmpty() },
                publishedAt = row.publishedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
            )
        }.distinctBy { it.id },
        received = rows.size
    )
}

/** The rows as shown: the fixed ones first, else as the site orders them (newest first). */
internal fun aimogeAnnouncementsInOrder(items: List<AimogeAnnouncement>): List<AimogeAnnouncement> =
    items.distinctBy { it.id }.sortedByDescending { it.pinned }

private fun AimogeAnnouncement.dateLabel(): String {
    val local = publishedAt?.toLocalDateTime(TimeZone.currentSystemDefault()) ?: return ""
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${local.year}/${two(local.month.ordinal + 1)}/${two(local.day)} ${two(local.hour)}:${two(local.minute)}"
}

// ---- The screen (shared by the four modes) ----

internal const val AIMOGE_ANNOUNCEMENTS_TITLE = "あいもげの告知"
internal const val AIMOGE_ANNOUNCEMENTS_PAGE = 30
private const val ANNOUNCEMENT_LINK_TAG = "address"

/**
 * The state of a place's 「あいもげの告知」: the dialog is part of the place itself, so the row that opens it needs only this.
 * Kept through a turn of the screen.
 */
@Composable
internal fun rememberAimogeAnnouncementsOpener(): () -> Unit {
    val open = rememberSaveable { mutableStateOf(false) }
    if (open.value) AimogeAnnouncementsDialog(onDismiss = { open.value = false })
    return remember(open) { { open.value = true } }
}

/**
 * あいもげの告知：運営のお知らせを新しい順に並べ、押すと本文を出す（読むだけ）。画面を開いた時と「更新」「続きを読む」を
 * 押した時だけ読みに行く。A page that fails leaves the rows already read, with the reason under them.
 */
@Composable
fun AimogeAnnouncementsDialog(onDismiss: () -> Unit, loader: suspend (limit: Int, offset: Int) -> String = ::fetchAimogeAnnouncements) {
    // One request at a time: [asked] counts the presses, and a newer one stops the read before it.
    var asked by remember { mutableIntStateOf(0) }
    var offset by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<AimogeAnnouncement>?>(null) }
    var next by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(asked) {
        val from = offset
        loading = true
        error = null
        runSuspendCatchingPreservingCancellation {
            val json = loader(AIMOGE_ANNOUNCEMENTS_PAGE, from)
            withContext(Dispatchers.Default) { parseAimogeAnnouncements(json) }
        }.onSuccess { page ->
            rows = aimogeAnnouncementsInOrder(if (from == 0) page.items else rows.orEmpty() + page.items)
            next = (from + page.received).takeIf { page.received >= AIMOGE_ANNOUNCEMENTS_PAGE }
        }.onFailure { error = it.message?.takeIf(String::isNotBlank) ?: "告知を読み込めませんでした" }
        loading = false
    }
    fun read(from: Int) {
        offset = from
        asked++
    }
    var selected by remember { mutableStateOf<AimogeAnnouncement?>(null) }
    var boardsShown by rememberSaveable { mutableStateOf(false) }
    if (boardsShown) AimogeBoardInfoDialog(onDismiss = { boardsShown = false })
    var mixShown by rememberSaveable { mutableStateOf(false) }
    // The thread opens under the dialogs, so both go.
    if (mixShown) AimogeMixDialog(onDismiss = { mixShown = false }, onOpened = { mixShown = false; onDismiss() })
    FutachaAppLockAwareWindow {
        AlertDialog(
            modifier = Modifier.testTag("aimoge-announcements"),
            onDismissRequest = onDismiss,
            title = { Text(AIMOGE_ANNOUNCEMENTS_TITLE) },
            text = {
                val shown = rows
                if (shown == null) {
                    if (loading) Spinner() else Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(error.orEmpty())
                        TextButton(onClick = { read(0) }) { Text("再読み込み") }
                    }
                } else if (shown.isEmpty() && next == null && error == null) {
                    Text("告知はありません")
                } else {
                    LazyColumn(Modifier.heightIn(max = 480.dp).testTag("aimoge-announcement-list")) {
                        uniqueItems(shown, key = { it.id }) { AnnouncementRow(it) { selected = it } }
                        item(key = "end") {
                            Column {
                                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                val from = next
                                if (loading) Spinner() else if (from != null) {
                                    TextButton(modifier = Modifier.testTag("aimoge-announcements-more"), onClick = { read(from) }) { Text("続きを読む") }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } },
            dismissButton = {
                TextButton(modifier = Modifier.testTag("aimoge-mix-open-window"), onClick = { mixShown = true }) { Text(AIMOGE_MIX_TITLE) }
                TextButton(modifier = Modifier.testTag("aimoge-board-info-open"), onClick = { boardsShown = true }) { Text(AIMOGE_BOARD_INFO_TITLE) }
                TextButton(enabled = !loading, onClick = { read(0) }) { Text("更新") }
            }
        )
    }
    selected?.let { announcement ->
        // The thread opens under the dialogs, so both go.
        AnnouncementDetail(announcement, onOpenThread = { InAppThreadLinks.open(it); selected = null; onDismiss() }) { selected = null }
    }
}

@Composable
internal fun Spinner() {
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator() }
}

@Composable
private fun announcementColor(announcement: AimogeAnnouncement): Color = when (announcement.level) {
    AimogeAnnouncementLevel.NORMAL -> Color.Unspecified
    AimogeAnnouncementLevel.IMPORTANT, AimogeAnnouncementLevel.EMERGENCY -> MaterialTheme.colorScheme.error
}

@Composable
private fun AnnouncementRow(announcement: AimogeAnnouncement, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp).testTag("aimoge-announcement-${announcement.id}")
    ) {
        AnnouncementFacts(announcement)
        Text(announcement.title, fontWeight = if (announcement.marks.isEmpty()) null else FontWeight.Bold)
    }
}

@Composable
private fun AnnouncementFacts(announcement: AimogeAnnouncement) {
    if (announcement.marks.isNotEmpty()) {
        Text("【${announcement.marks}】", color = announcementColor(announcement), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
    val facts = listOfNotNull(announcement.dateLabel().takeIf { it.isNotEmpty() }, announcement.author)
    if (facts.isNotEmpty()) {
        Text(facts.joinToString("　"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AnnouncementDetail(announcement: AimogeAnnouncement, onOpenThread: (String) -> Unit, onDismiss: () -> Unit) {
    val openUrl = rememberUrlLauncher()
    FutachaAppLockAwareWindow {
        AlertDialog(
            modifier = Modifier.testTag("aimoge-announcement-detail"),
            onDismissRequest = onDismiss,
            title = { Text(announcement.title) },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    AnnouncementFacts(announcement)
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    AnnouncementBody(announcement.body) { address ->
                        // A thread opens in the app, as a thread's address in a post does; the rest goes to the browser.
                        val thread = InAppThreadLinks.firstIn(address)
                        if (thread != null) onOpenThread(thread) else openUrl(address)
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("戻る") } }
        )
    }
}

private val announcementLinkTags = listOf(ANNOUNCEMENT_LINK_TAG)
private val everyAnnouncementLink: (BodyLink) -> Boolean = { true }

@Composable
internal fun AnnouncementBody(body: AimogeAnnouncementText, onOpen: (String) -> Unit) {
    val linkColor = MaterialTheme.colorScheme.primary
    val shown = remember(body, linkColor) {
        AnnotatedString.Builder(body.text).apply {
            body.bold.forEach { addStyle(SpanStyle(fontWeight = FontWeight.Bold), it.first, it.last + 1) }
            body.links.forEach { (range, address) ->
                addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), range.first, range.last + 1)
                addStringAnnotation(ANNOUNCEMENT_LINK_TAG, address, range.first, range.last + 1)
            }
        }.toAnnotatedString()
    }
    val links = rememberBodyLinks(shown, announcementLinkTags, everyAnnouncementLink) { onOpen(it.item) }
    BodyLinkTouches { Text(links.text, modifier = Modifier.testTag("aimoge-announcement-body")) }
}
