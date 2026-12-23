package com.valoser.futacha.shared.ui.board.mix

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valoser.futacha.shared.ui.lazy.uniqueItems
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf
import com.valoser.futacha.shared.mix.*
import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.coroutines.launch
/**
 * What the edit dialog is doing. Only [Editing] takes a change, a save, a delete or a close: a save (with its R18
 * confirmation) or a delete under way holds the whole dialog, so a name typed or a board ticked during the save is never
 * closed away by the earlier save's success, and a delete runs once.
 */
internal enum class MixEditStep { Editing, Saving, Deleting }

/** Edit one MIX: name and member boards (max 10). Shared by every mode; a mode only chooses where to show it. */
@Composable
fun MixEditDialog(
    definition: MixDefinition,
    registeredBoards: List<BoardSummary>,
    store: ClassicStore,
    onDismiss: () -> Unit,
    onDeleted: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val confirmMembers = rememberMixR18Confirmation(store)
    var step by remember(definition.id) { mutableStateOf(MixEditStep.Editing) }
    val editing = step == MixEditStep.Editing
    var name by remember(definition.id) { mutableStateOf(definition.name) }
    val candidates = remember(definition.members, registeredBoards) {
        mixEditCandidates(definition, registeredBoards)
    }
    var selected by remember(definition.id) {
        mutableStateOf(definition.members.mapNotNull { storeCanonicalBoardUrlOf(it) ?: it }.toSet())
    }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = { if (step == MixEditStep.Editing) onDismiss() },
        title = { Text("まとめカタログを編集") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    name, { if (step == MixEditStep.Editing) name = it }, singleLine = true, enabled = editing,
                    label = { Text("名前") }, modifier = Modifier.testTag("mix-edit-name")
                )
                Text("板（${selected.size}/$MAX_MIX_MEMBERS）", modifier = Modifier.padding(top = 8.dp))
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    uniqueItems(candidates, key = { it.first }) { (canonical, board) ->
                        MixMemberRow(canonical, board.name, canonical in selected, editing) { on ->
                            if (step != MixEditStep.Editing) return@MixMemberRow
                            selected = if (on) {
                                if (selected.size >= MAX_MIX_MEMBERS) { error = "板は${MAX_MIX_MEMBERS}個までです"; selected } else selected + canonical
                            } else selected - canonical
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = editing, onClick = {
                if (step != MixEditStep.Editing) return@TextButton
                // Set before the work starts (a second press in the same frame finds it), and what is saved is what was
                // on screen at the press.
                step = MixEditStep.Saving
                val savedName = name
                val savedSelection = selected
                scope.launch {
                    var closed = false
                    try {
                        // Keep members that are not in the registered list (paused or removed boards) in their place.
                        val kept = definition.members.filter { m -> (storeCanonicalBoardUrlOf(m) ?: m) in savedSelection }
                        val added = candidates.map { it.first }.filter { it in savedSelection && kept.none { m -> (storeCanonicalBoardUrlOf(m) ?: m) == it } }
                        if (!confirmMembers(added)) return@launch
                        when (val r = MixStore(store).update(definition.id) { it.copy(name = savedName, members = kept + added) }) {
                            MixWriteResult.Ok -> { closed = true; onDismiss() }
                            is MixWriteResult.Refused -> error = r.message
                        }
                    } finally { if (!closed) step = MixEditStep.Editing }
                }
            }, modifier = Modifier.testTag("mix-edit-save")) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(enabled = editing, onClick = { if (step == MixEditStep.Editing) confirmDelete = true },
                    modifier = Modifier.testTag("mix-edit-delete")) { Text("削除") }
                TextButton(enabled = editing, onClick = { if (step == MixEditStep.Editing) onDismiss() },
                    modifier = Modifier.testTag("mix-edit-cancel")) { Text("キャンセル") }
            }
        }
    ) }
    if (confirmDelete) {
        MixDeleteConfirmDialog(definition.name, editing, onCancel = { if (step == MixEditStep.Editing) confirmDelete = false }) {
            if (step != MixEditStep.Editing) return@MixDeleteConfirmDialog
            step = MixEditStep.Deleting
            scope.launch {
                var closed = false
                try {
                    when (val r = MixStore(store).delete(definition.id)) {
                        MixWriteResult.Ok -> { closed = true; confirmDelete = false; onDeleted() }
                        is MixWriteResult.Refused -> { confirmDelete = false; error = r.message }
                    }
                } finally { if (!closed) step = MixEditStep.Editing }
            }
        }
    }
}

/** One board of the MIX. Owner 2026-12-09 (standard parts): the row is the checkbox, for a tap on the name and TalkBack. */
@Composable
private fun MixMemberRow(canonical: String, name: String, checked: Boolean, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag("mix-member-$canonical").toggleable(
            value = checked,
            enabled = enabled,
            role = androidx.compose.ui.semantics.Role.Checkbox,
            onValueChange = onToggle
        ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(name)
    }
}

@Composable
private fun MixDeleteConfirmDialog(name: String, enabled: Boolean, onCancel: () -> Unit, onDelete: () -> Unit) {
    com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("「${name}」を削除しますか？") },
        text = { Text("板やスレッドは消えません。") },
        confirmButton = {
            TextButton(enabled = enabled, onClick = onDelete, modifier = Modifier.testTag("mix-edit-delete-confirm")) { Text("削除") }
        },
        dismissButton = { TextButton(enabled = enabled, onClick = onCancel) { Text("キャンセル") } }
    ) }
}

/** Keep missing members visible and removable, without dropping them just by opening the editor. */
internal fun mixEditCandidates(definition: MixDefinition, registeredBoards: List<BoardSummary>): List<Pair<String, BoardSummary>> {
    val registered = registeredBoards.mapNotNull { board -> storeCanonicalBoardUrlOf(board.url)?.let { it to board } }.distinctBy { it.first }.toMap()
    val members = definition.members.map { storeCanonicalBoardUrlOf(it) ?: it }
    return (members + registered.keys).distinct().map { url ->
        val reason = if (com.valoser.futacha.shared.site.aimogeBoardShapeOf(url) != null &&
            !com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled) "あいもげ無効" else "未登録"
        url to (registered[url] ?: BoardSummary(url, "$url（$reason）", "", url, ""))
    }
}
