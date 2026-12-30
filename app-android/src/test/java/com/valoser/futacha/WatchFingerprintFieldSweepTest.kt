package com.valoser.futacha

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadStatus
import com.valoser.futacha.shared.model.ThreadViewedSnapshot
import com.valoser.futacha.shared.watch.WatchSnapshotBuilder
import com.valoser.futacha.shared.watch.toWatchThreadKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * The change check of the history ([watchSnapshotFingerprint]) differs whenever what the builder sends of a row differs:
 * each field of a history row (and of what it holds) is changed alone, by reflection, so a field added later is changed
 * too, and a type the sweep cannot change fails it. Before, the check listed fields by hand and left out the count read
 * on the phone, which the builder sends: reading on in a thread sent nothing to the watch.
 */
class WatchFingerprintFieldSweepTest {
    private val entry = ThreadHistoryEntry(
        threadId = "123", boardId = "may-b", title = "スレ", titleImageUrl = "https://may.2chan.net/b/thumb/1s.jpg",
        boardName = "may/b", boardUrl = "https://may.2chan.net/b/res/123.htm", lastVisitedEpochMillis = 1_700_000_000_000L,
        replyCount = 10, lastReadItemIndex = 2, lastReadItemOffset = 3, lastReadPostId = "9", hasAutoSave = false,
        isAutoRefreshDisabled = false, lastConfirmedAliveEpochMillis = 1_699_000_000_000L, hasSelfPost = false,
        lastSelfPostEpochMillis = 1_698_000_000_000L, threadStatus = ThreadStatus(),
        lastViewedSnapshot = ThreadViewedSnapshot(postCount = 6, lastPostId = "8", viewedAtEpochMillis = 1_700_000_000_000L),
    )

    private val builder = WatchSnapshotBuilder(nowMillis = { 1_700_000_100_000L })
    private val board = BoardSummary("may-b", "may/b", "二次元", "https://may.2chan.net/b/futaba.php", "")

    /** What the phone sends of [row] in each way it is built: with no board known and with its board, the count taken or not. */
    private fun sent(row: ThreadHistoryEntry) = listOf(emptyList(), listOf(board)).flatMap { boards ->
        listOf(emptyMap(), mapOf(entry.toWatchThreadKey() to 3)).map { taken ->
            builder.build(boards = boards, history = listOf(row), watchWords = listOf("スレ"), previousReplyCounts = taken).threads
        }
    }

    @Test fun everyFieldTheBuilderSendsChangesTheCheck() {
        val changes = changes(entry)
        assertTrue("fields changed: ${changes.size}", changes.size >= 18)
        val sentChanges = changes.filter { (_, changed) -> sent(changed as ThreadHistoryEntry) != sent(entry) }.map { it.first }
        assertTrue("the count read on the phone is sent", "lastViewedSnapshot.postCount" in sentChanges)
        val missed = changes.filter { (name, changed) ->
            name in sentChanges && listOf(changed as ThreadHistoryEntry).watchSnapshotFingerprint() == listOf(entry).watchSnapshotFingerprint()
        }.map { it.first }
        assertEquals("sent differently, the check sees no change", emptyList<String>(), missed)
        // What the previews are read from changes the check too.
        assertNotEquals(listOf(entry.copy(hasAutoSave = true)).watchSnapshotFingerprint(), listOf(entry).watchSnapshotFingerprint())
    }

    /** The fields a value is made of. A row's memo is not one: it only keeps what was read from the others. */
    private fun fieldsOf(type: Class<*>): List<Field> =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && it.type.simpleName != "HistoryRowMemo" }.onEach { it.isAccessible = true }

    /** [value] made again with [field] set to [newValue] (its primary constructor, every other field as it was). */
    private fun rebuilt(value: Any, field: Field, newValue: Any?): Any {
        val fields = fieldsOf(value.javaClass)
        val constructor = value.javaClass.declaredConstructors.single { it.parameterCount == fields.size && !it.isSynthetic }
        constructor.isAccessible = true
        return constructor.newInstance(*fields.map { if (it == field) newValue else it.get(value) }.toTypedArray())
    }

    /** Each field of [value] changed alone, as (its path, the changed value); a model class inside is changed field by field. */
    private fun changes(value: Any): List<Pair<String, Any>> = fieldsOf(value.javaClass).flatMap { field ->
        val current = field.get(value)
        val changed: List<Pair<String, Any?>> = when (field.type) {
            String::class.java -> listOf(field.name to "${current}変")
            Int::class.javaPrimitiveType, Int::class.javaObjectType -> listOf(field.name to ((current as Int?) ?: 0) + 7)
            Long::class.javaPrimitiveType, Long::class.javaObjectType -> listOf(field.name to ((current as Long?) ?: 0L) + 1_000L)
            Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> listOf(field.name to !(current as Boolean))
            else -> if (current != null && field.type.name.startsWith("com.valoser.futacha.shared.model.")) {
                changes(current).map { (path, inner) -> "${field.name}.$path" to inner }
            } else {
                fail("the sweep cannot change ${field.name} (${field.type.name}): add a changed value for it"); emptyList()
            }
        }
        changed.map { (path, newValue) -> path to rebuilt(value, field, newValue) }
    }
}
