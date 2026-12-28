package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import com.valoser.futacha.shared.network.aimoge.AimogeDelChoice
import com.valoser.futacha.shared.network.aimoge.AimogeReportReason
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.network.aimoge.AimogeNotices
import com.valoser.futacha.shared.network.aimoge.AimogePages
import com.valoser.futacha.shared.network.aimoge.AimogePromptRequest
import com.valoser.futacha.shared.network.aimoge.AimogePrompts
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.classic.AimogeBoardIcons
import com.valoser.futacha.shared.util.fieldEdit

const val AIMOGE_CONSENT_TITLE = "あいもげの削除キー"
const val AIMOGE_CONSENT_TEXT =
    "あいもげのそうだね・del・アンケート・通報・書き込みには、あいもげの削除キーを一緒に送ります。" +
        "キーはこの端末で作り、あいもげのアカウントに結びつきます（ふたばの削除キーとは別です）。送ってよいですか？" +
        "後から設定の「あいもげ」で取り消せます。"

/**
 * Shows, in every mode, what a write asks at the moment of the tap ([AimogePrompts]): あいもげ's delete-key consent,
 * approval (opens the 「あいもげ」 settings) and confirmations, ふたボード's check of the person; and the short message after a
 * poll answer.
 */
@Composable
fun AimogeWritePromptHost(store: ClassicStore) {
    // ふたボード's check is asked here too, whether あいもげ is on or not.
    if (AimogeAvailability.sitesEnabled) androidx.compose.runtime.LaunchedEffect(store) { AimogeBoardIcons.load(store) }
    DisposableEffect(Unit) {
        AimogePrompts.attachHost()
        onDispose { AimogePrompts.detachHost() }
    }
    // A question left open under the app lock is answered "no", so other writes are not held waiting (audit P2-L3).
    val unlocked = com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked.current
    androidx.compose.runtime.LaunchedEffect(unlocked) { if (!unlocked) AimogePrompts.answerOpenQuestionsNo() }
    val current by AimogePrompts.current.collectAsStateWithLifecycle()
    val notices by AimogeNotices.queue.collectAsStateWithLifecycle()
    var settingsOpen by remember { mutableStateOf(false) }
    val page by AimogePages.open.collectAsStateWithLifecycle()
    page?.let { AimogePageDialog(it) { AimogePages.close(it) } }

    current?.let { (request, answer) ->
        when (request) {
                is AimogePromptRequest.FutaboardCheck -> androidx.compose.runtime.key(answer) {
                    com.valoser.futacha.shared.ui.futaboard.FutaboardCheckDialog(request.page) { answer.complete(it) }
                }
                AimogePromptRequest.DeleteKeyConsent -> FutachaAppLockAwareWindow { AlertDialog(
                    onDismissRequest = { answer.complete(false) },
                    title = { Text(AIMOGE_CONSENT_TITLE) },
                    text = { Text(AIMOGE_CONSENT_TEXT) },
                    confirmButton = { TextButton(onClick = { answer.complete(true) }, modifier = Modifier.testTag("aimoge-consent-yes")) { Text("送る") } },
                    dismissButton = { TextButton(onClick = { answer.complete(false) }, modifier = Modifier.testTag("aimoge-consent-no")) { Text("送らない") } }
                ) }
                AimogePromptRequest.Approval -> FutachaAppLockAwareWindow { AlertDialog(
                    onDismissRequest = { answer.complete(false) },
                    title = { Text("あいもげの承認") },
                    text = { Text("あいもげに書き込むには、ブラウザで承認が要ります。承認した後に、何かを自動で送ることはありません。下書きは残っています。") },
                    confirmButton = {
                        TextButton(onClick = { answer.complete(true); settingsOpen = true }, modifier = Modifier.testTag("aimoge-approval-open")) { Text("承認へ") }
                    },
                    dismissButton = { TextButton(onClick = { answer.complete(false) }) { Text("やめる") } }
                ) }
                is AimogePromptRequest.Confirm -> FutachaAppLockAwareWindow { AlertDialog(
                    onDismissRequest = { answer.complete(false) },
                    title = { Text("確かめ") },
                    text = { Text(request.message) },
                    confirmButton = { TextButton(onClick = { answer.complete(true) }, modifier = Modifier.testTag("aimoge-confirm-yes")) { Text("送る") } },
                    dismissButton = { TextButton(onClick = { answer.complete(false) }) { Text("やめる") } }
                ) }
        }
    }
    val delChoice by AimogePrompts.delChoice.collectAsStateWithLifecycle()
    val choice by AimogePrompts.choice.collectAsStateWithLifecycle()
    AimogeQuestionDialogs(delChoice, choice)
    AimogeNoticeDialog(notices.firstOrNull()?.takeIf { current == null && delChoice == null && choice == null })
    if (settingsOpen) AimogeSettingsDialog(store) { settingsOpen = false }
}

/**
 * The del-or-report and choice questions. Each question has its own dialog state (keyed by its answer): a report's
 * reason and text, or a choice, typed for one question never carry to the next one drawn in the same place (two
 * questions in a row can replace each other within one frame, with no empty frame between).
 */
@Composable
internal fun AimogeQuestionDialogs(
    delChoice: kotlinx.coroutines.CompletableDeferred<AimogeDelChoice?>?,
    choice: Pair<com.valoser.futacha.shared.network.aimoge.AimogeChoiceRequest, kotlinx.coroutines.CompletableDeferred<Int?>>?,
) {
    delChoice?.let { answer -> androidx.compose.runtime.key(answer) { AimogeDelOrReportDialog(answer) } }
    choice?.let { (request, answer) -> androidx.compose.runtime.key(answer) { AimogeChoiceDialog(request, answer) } }
}

@Composable
private fun AimogeDelOrReportDialog(answer: kotlinx.coroutines.CompletableDeferred<AimogeDelChoice?>) {
    var reporting by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf(AimogeReportReason.SPAM) }
    var detail by remember { mutableStateOf("") }
    FutachaAppLockAwareWindow {
        AlertDialog(
            onDismissRequest = { answer.complete(null) },
            title = { Text(if (reporting) "通報の理由" else "del・通報") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!reporting) {
                        Text("delはふたばと同じ印です。あいもげの運営へ知らせるときは「通報」を選んでください。")
                    } else {
                        AimogeReportReason.entries.forEach { r ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("aimoge-report-${r.wire}").selectable(selected = reason == r, onClick = { reason = r })) {
                                RadioButton(selected = reason == r, onClick = { reason = r })
                                Text(r.label)
                            }
                        }
                        OutlinedTextField(
                            value = detail,
                            onValueChange = { detail = fieldEdit(detail, it, com.valoser.futacha.shared.network.aimoge.AIMOGE_REPORT_DETAIL_MAX) },
                            label = { Text("くわしく（任意）") },
                            modifier = Modifier.testTag("aimoge-report-detail")
                        )
                    }
                }
            },
            confirmButton = {
                if (!reporting) TextButton(onClick = { answer.complete(AimogeDelChoice.Del) }, modifier = Modifier.testTag("aimoge-del")) { Text("del") }
                else TextButton(onClick = { answer.complete(AimogeDelChoice.Report(reason, detail)) }, modifier = Modifier.testTag("aimoge-report-send")) { Text("通報する") }
            },
            dismissButton = {
                Row {
                    if (!reporting) TextButton(onClick = { reporting = true }, modifier = Modifier.testTag("aimoge-report")) { Text("通報") }
                    TextButton(onClick = { answer.complete(null) }) { Text("やめる") }
                }
            }
        )
    }
}

@Composable
private fun AimogeChoiceDialog(request: com.valoser.futacha.shared.network.aimoge.AimogeChoiceRequest, answer: kotlinx.coroutines.CompletableDeferred<Int?>) {
    var selected by remember(request) { mutableIntStateOf(request.initial) }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = { answer.complete(null) },
        title = { Text(request.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (request.text.isNotEmpty()) Text(request.text)
                request.options.forEachIndexed { i, label ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("${request.tag}-$i").selectable(selected = selected == i, onClick = { selected = i })) {
                        RadioButton(selected = selected == i, onClick = { selected = i })
                        Text(label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { answer.complete(selected) }, modifier = Modifier.testTag("${request.tag}-ok")) { Text(request.confirmLabel) } },
        dismissButton = { TextButton(onClick = { answer.complete(null) }, modifier = Modifier.testTag("${request.tag}-cancel")) { Text("やめる") } }
    ) }
}

/**
 * The first waiting message, under its own number: its OK and its dismissal close that number only, and a dialog is
 * made anew for each number (a second message never takes over a dialog closing).
 */
@Composable
internal fun AimogeNoticeDialog(notice: com.valoser.futacha.shared.network.aimoge.AimogeNotice?) {
    if (notice == null) return
    androidx.compose.runtime.key(notice.number) {
        FutachaAppLockAwareWindow {
            AlertDialog(
                onDismissRequest = { AimogeNotices.close(notice.number) },
                text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(notice.text, modifier = Modifier.testTag("aimoge-notice")) } },
                confirmButton = { TextButton(onClick = { AimogeNotices.close(notice.number) }) { Text("OK") } }
            )
        }
    }
}
