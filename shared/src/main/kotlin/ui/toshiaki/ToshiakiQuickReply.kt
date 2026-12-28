@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicOpeningTextPlacement
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicDraftWithOpeningText
import com.valoser.futacha.shared.state.classicstore.deleteCompatPostAttachment
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.ScreenMoves
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.OutlivesTheScreen
import kotlin.time.Clock

/**
 * What 「クイック」 does with a writing not sent yet: the setting 「クイックの時の書きかけ」. The original app opened with the
 * quote alone and lost the writing unasked; ふたちゃ 15.0–15.4 always kept it, and the quote came after words meant for
 * another post. The person says which, once or each time.
 */
internal enum class QuickReplyUnsent(val label: String, val stored: String) {
    ASK("毎回たずねる", "ask"), QUOTE_ONLY("消して引用だけにする", "quote"), APPEND("続きに引用を足す", "append");

    companion object {
        /** An unset or unknown value asks: nothing is lost by it. */
        fun of(value: String?): QuickReplyUnsent =
            value?.trim().let { text -> entries.firstOrNull { it.stored == text || it.label == text } } ?: ASK

        fun chosen(preferences: Map<String, String>): QuickReplyUnsent = of(preferences[TOSHIAKI_QUICK_REPLY_UNSENT_STORAGE_KEY])
    }
}

internal const val TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY = "controlQuickReplyUnsent"
internal const val TOSHIAKI_QUICK_REPLY_UNSENT_STORAGE_KEY = "compat.control.$TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY"
internal const val TOSHIAKI_QUICK_REPLY_UNSENT_TITLE = "クイックの時の書きかけ"

/** How a quick quote ended. */
internal sealed interface QuickQuotePlaced {
    /** The draft holds it; [droppedAttachment] is the picture of the writing taken away, which no draft names now. */
    data class Placed(val droppedAttachment: String?) : QuickQuotePlaced

    /** [unsent] is there and the person has not said what becomes of it: nothing was changed. */
    data class AskFirst(val unsent: ClassicReplyDraft) : QuickQuotePlaced
}

/** Puts [text] into the tab's draft as [choice] says. Judged and written in one change of the store. */
@OutlivesTheScreen
internal suspend fun placeQuickQuote(store: ClassicStore, tabKey: String, text: String, choice: QuickReplyUnsent, nowMillis: Long): QuickQuotePlaced {
    var placed: QuickQuotePlaced = QuickQuotePlaced.Placed(null)
    val _ = store.editDraft(tabKey) { old ->
        val unsent = old?.takeIf { it.subject.isNotEmpty() || it.comment.isNotBlank() || it.attachmentUri != null }
        val placement = when (if (unsent == null) QuickReplyUnsent.APPEND else choice) {
            QuickReplyUnsent.APPEND -> ClassicOpeningTextPlacement.AFTER_UNSENT_TEXT
            QuickReplyUnsent.QUOTE_ONLY -> ClassicOpeningTextPlacement.NEW_WRITING_BY_THE_PERSONS_CHOICE
            QuickReplyUnsent.ASK -> null
        }
        if (placement == null) {
            placed = QuickQuotePlaced.AskFirst(checkNotNull(unsent))
            return@editDraft null
        }
        classicDraftWithOpeningText(old, tabKey, text, placement, nowMillis).also { now ->
            placed = QuickQuotePlaced.Placed(old?.attachmentUri?.takeIf { it != now.attachmentUri })
        }
    }
    return placed
}

private sealed interface QuickReplyStep {
    /** The form left before still sends or keeps its draft; what it writes last would go over the quote. */
    class Waiting : QuickReplyStep
    class Asking(val text: String, val unsent: ClassicReplyDraft) : QuickReplyStep
}

@Stable
private class QuickReplyWindow {
    var step by mutableStateOf<QuickReplyStep?>(null)
    /** 「次からも同じにする」 of the window that is open: off again each time. */
    var keeps by mutableStateOf(false)

    /** Closes [one] if it is the window still open; true once, so a second press before the next frame does nothing. */
    fun take(one: QuickReplyStep): Boolean {
        if (step !== one) return false
        step = null
        return true
    }
}

/**
 * 「クイック」: the reply screen with the post quoted. A person who went elsewhere meanwhile (or closed the window) is
 * taken nowhere, and the draft stays as it was.
 */
@Composable
internal fun rememberToshiakiQuickReply(
    tabKey: String, preferences: Map<String, String>, store: ClassicStore, storeWork: ToshiakiStoreWork, fileSystem: FileSystem?,
    moves: ScreenMoves, onOpenPost: () -> Unit
): (String) -> Unit {
    val window = remember(tabKey) { QuickReplyWindow() }
    val openPost by rememberUpdatedState(onOpenPost)
    fun place(text: String, choice: QuickReplyUnsent) {
        val move = moves.ask()
        val _ = storeWork.launchTold("quick reply draft", "返信画面を開けませんでした") {
            ToshiakiPostWork.previous(tabKey)?.let { previous ->
                val waiting = QuickReplyStep.Waiting()
                if (moves.isLatest(move)) window.step = waiting
                try { previous.join() } finally { val _ = window.take(waiting) }
            }
            if (!moves.isLatest(move)) return@launchTold
            when (val placed = placeQuickQuote(store, tabKey, text, choice, Clock.System.now().toEpochMilliseconds())) {
                is QuickQuotePlaced.AskFirst -> {
                    val _ = moves.showIfLatest(move) { window.keeps = false; window.step = QuickReplyStep.Asking(text, placed.unsent) }
                }
                is QuickQuotePlaced.Placed -> {
                    val _ = moves.showIfLatest(move) { openPost() }
                    // Only now that the stored draft no longer names it.
                    val dropped = placed.droppedAttachment
                    if (dropped != null && fileSystem != null) {
                        deleteCompatPostAttachment(fileSystem, dropped, deleteContainer = true)
                            .onFailure { Logger.w("CompatPost", "Could not remove the picture of a writing the person dropped") }
                    }
                }
            }
        }
    }
    when (val step = window.step) {
        null -> Unit
        is QuickReplyStep.Waiting -> FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (window.take(step)) { val _ = moves.ask() } },
            text = { Text("前の書き込みの処理が終わるのを待っています…") },
            confirmButton = { TextButton(onClick = { if (window.take(step)) { val _ = moves.ask() } }) { Text("やめる") } }
        ) }
        is QuickReplyStep.Asking -> QuickReplyUnsentDialog(
            unsent = step.unsent, keeps = window.keeps, onKeeps = { window.keeps = it },
            onChoose = { choice ->
                if (window.take(step)) {
                    if (window.keeps) {
                        val _ = storeWork.launchTold("quick reply setting", "「$TOSHIAKI_QUICK_REPLY_UNSENT_TITLE」を保存できませんでした") {
                            store.savePreference(TOSHIAKI_QUICK_REPLY_UNSENT_STORAGE_KEY, choice.stored)
                        }
                    }
                    place(step.text, choice)
                }
            },
            onClose = { val _ = window.take(step) },
        )
    }
    val start by rememberUpdatedState<(String) -> Unit> { text -> place(text, QuickReplyUnsent.chosen(preferences)) }
    return remember(window) { { text -> start(text) } }
}

/** The writing not sent yet, and what becomes of it. */
@Composable
internal fun QuickReplyUnsentDialog(
    unsent: ClassicReplyDraft, keeps: Boolean, onKeeps: (Boolean) -> Unit, onChoose: (QuickReplyUnsent) -> Unit, onClose: () -> Unit
) {
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onClose,
        title = { Text("書きかけがあります") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            val written = listOf(unsent.subject, unsent.comment.trim()).filter(String::isNotBlank).joinToString("\n")
            if (written.isNotEmpty()) Text(written, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            if (unsent.attachmentUri != null) Text("（添付ファイルあり）", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { onChoose(QuickReplyUnsent.QUOTE_ONLY) }, modifier = Modifier.fillMaxWidth()) { Text(QuickReplyUnsent.QUOTE_ONLY.label) }
            TextButton(onClick = { onChoose(QuickReplyUnsent.APPEND) }, modifier = Modifier.fillMaxWidth()) { Text(QuickReplyUnsent.APPEND.label) }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(keeps, role = Role.Checkbox, onValueChange = onKeeps),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = keeps, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
                Text("次からも同じにする")
            }
            if (keeps) Text("設定の「$TOSHIAKI_QUICK_REPLY_UNSENT_TITLE」で、いつでも変えられます", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(onClick = onClose) { Text("やめる") } }
    ) }
}
