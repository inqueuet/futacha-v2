package com.valoser.futacha.shared.state.classicstore

import android.content.ContentValues
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicWorkspaceRecord
import com.valoser.futacha.shared.classic.ClosedCompatTab
import com.valoser.futacha.shared.classic.UNSENT_REPLY_DRAFT_SQL
import com.valoser.futacha.shared.classic.holdsUnsentContent
import com.valoser.futacha.shared.classic.SelectorPresentation

// Tab, closed-tab, tab-view, draft and workspace rows of the store. Split out of AndroidCompatibilityStore; the store calls
// them inside its transactions.

/**
 * What becomes of a tab's reply draft when the tab row goes: the draft row goes with it (the foreign key cascades), so
 * every removal says where the unsent words and picture went, and [deleteTabAndRetainSnapshot] checks it inside the
 * same transaction (a wrong answer throws and the whole change rolls back).
 */
internal sealed interface TabDraftFate {
    /** The person closed the tab: [closed] holds the draft as it is now, and the record keeps its picture. */
    data class KeptInClosedRecord(val closed: ClosedCompatTab) : TabDraftFate

    /** The tab goes without the person asking (the limit's trim): only a tab whose draft holds nothing unsent. */
    data object NothingUnsent : TabDraftFate

    /** The row is gone already (a board the person deleted took its tabs); only the snapshot's access goes. */
    data object AlreadyGone : TabDraftFate
}

/** The one place a tab row is removed (a structural test keeps it so). */
internal fun ClassicSql.deleteTabAndRetainSnapshot(tabKey: String, draftFate: TabDraftFate) {
    val draft = readDraft(tabKey)
    when (draftFate) {
        is TabDraftFate.KeptInClosedRecord -> check(draftFate.closed.tab.key == tabKey && draftFate.closed.draft == draft) {
            "a closed tab's record must hold its draft as it is"
        }
        TabDraftFate.NothingUnsent -> check(draft?.holdsUnsentContent != true) { "a tab holding an unsent draft is not removed unasked" }
        TabDraftFate.AlreadyGone -> check(!tabRowExists(tabKey)) { "the tab row is still there" }
    }
    removeThreadSnapshotAccess(tabKey)
    delete("compat_tab", "tab_key=?", arrayOf(tabKey))
}

/** The one place a draft row is removed (a structural test keeps it so): the person's discard, a sent post, a mode's mirror. */
internal fun ClassicSql.removeDraftRow(tabKey: String) {
    delete("compat_reply_draft", "tab_key=?", arrayOf(tabKey))
}

internal fun ClassicSql.tabRowExistsForDraft(tabKey: String): Boolean = tabRowExists(tabKey)

private fun ClassicSql.tabRowExists(tabKey: String): Boolean =
    query("compat_tab", arrayOf("tab_key"), "tab_key=?", arrayOf(tabKey), null, null, null, "1").use { it.moveToFirst() }

/** The tabs whose draft holds something unsent ([holdsUnsentContent]): the trim leaves them. */
internal fun ClassicSql.readTabKeysHoldingUnsentDrafts(): Set<String> =
    query("compat_reply_draft", arrayOf("tab_key"), UNSENT_REPLY_DRAFT_SQL, null, null, null, null).use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

internal fun ClassicSql.readAllTabViews(): List<ClassicSharedTabView> = query(
    "compat_tab_view", arrayOf("tab_key", "profile", "ordinal", "added_at"),
    "EXISTS(SELECT 1 FROM compat_tab WHERE compat_tab.tab_key=compat_tab_view.tab_key)", null,
    null, null, "profile ASC, ordinal ASC"
).use { cursor ->
    buildList { while (cursor.moveToNext()) add(ClassicSharedTabView(cursor.getString(0), cursor.getString(1), cursor.getInt(2), cursor.getLong(3))) }
}

internal fun ClassicSql.replaceAllTabViews(profiles: Set<String>, views: List<ClassicSharedTabView>) {
    profiles.forEach { profile -> delete("compat_tab_view", "profile=?", arrayOf(profile)) }
    views.filter { it.profile in profiles }.distinctBy { it.profile to it.tabKey }.forEach { view ->
        execSQL(
            "INSERT INTO compat_tab_view(tab_key, profile, ordinal, added_at) " +
                "SELECT ?, ?, ?, ? WHERE EXISTS(SELECT 1 FROM compat_tab WHERE tab_key=?)",
            arrayOf<Any?>(view.tabKey, view.profile, view.ordinal, view.addedAtEpochMillis, view.tabKey)
        )
    }
}

internal fun ClassicSql.readDraftAttachmentLocatorsForBoard(boardKey: String): Set<String> = buildSet {
    rawQuery(
        "SELECT d.attachment_uri FROM compat_reply_draft d JOIN compat_tab t ON t.tab_key=d.tab_key WHERE t.board_key=? AND d.attachment_uri IS NOT NULL",
        arrayOf(boardKey)
    ).use { cursor ->
        while (cursor.moveToNext()) cursor.getString(0)?.let(::add)
    }
    query(
        "compat_build_draft",
        arrayOf("attachment_uri"),
        "board_key=? AND attachment_uri IS NOT NULL",
        arrayOf(boardKey),
        null,
        null,
        null
    ).use { cursor ->
        while (cursor.moveToNext()) cursor.getString(0)?.let(::add)
    }
}

internal fun ClassicSql.upsertDraft(draft: ClassicReplyDraft) {
    val values = ContentValues().apply {
        put("tab_key", draft.tabKey)
        put("name", draft.name)
        put("email", draft.email)
        put("subject", draft.subject)
        put("comment", draft.comment)
        put("attachment_uri", draft.attachmentUri)
        put("attachment_handwriting", if (draft.attachmentIsHandwriting) 1 else 0)
        put("delete_key", draft.deleteKey)
        put("updated_at", draft.updatedAtEpochMillis)
    }
    if (update("compat_reply_draft", values, "tab_key=?", arrayOf(draft.tabKey)) == 0) {
        insertOrThrow("compat_reply_draft", null, values)
    }
}

internal fun ClassicSql.readDraft(tabKey: String): ClassicReplyDraft? = query(
    "compat_reply_draft",
    arrayOf("tab_key", "name", "email", "subject", "comment", "attachment_uri", "delete_key", "updated_at", "attachment_handwriting"),
    "tab_key=?",
    arrayOf(tabKey),
    null,
    null,
    null,
    "1"
).use { cursor ->
    if (!cursor.moveToFirst()) null else ClassicReplyDraft(
        tabKey = cursor.getString(0),
        name = cursor.getString(1),
        email = cursor.getString(2),
        subject = cursor.getString(3),
        comment = cursor.getString(4),
        attachmentUri = cursor.getNullableString(5),
        deleteKey = cursor.getString(6),
        updatedAtEpochMillis = cursor.getLong(7),
        attachmentIsHandwriting = cursor.getInt(8) != 0
    )
}

internal fun ClassicSql.upsertBuildDraft(draft: ClassicBuildDraft) {
    val values = ContentValues().apply {
        put("board_key", draft.boardKey)
        put("name", draft.name)
        put("email", draft.email)
        put("subject", draft.subject)
        put("comment", draft.comment)
        put("attachment_uri", draft.attachmentUri)
        put("attachment_handwriting", if (draft.attachmentIsHandwriting) 1 else 0)
        put("delete_key", draft.deleteKey)
        put("updated_at", draft.updatedAtEpochMillis)
    }
    if (update("compat_build_draft", values, "board_key=?", arrayOf(draft.boardKey)) == 0) {
        insertOrThrow("compat_build_draft", null, values)
    }
}

internal fun ClassicSql.readBuildDraft(boardKey: String): ClassicBuildDraft? = query(
    "compat_build_draft",
    arrayOf("board_key", "name", "email", "subject", "comment", "attachment_uri", "delete_key", "updated_at", "attachment_handwriting"),
    "board_key=?",
    arrayOf(boardKey),
    null,
    null,
    null,
    "1"
).use { cursor ->
    if (!cursor.moveToFirst()) null else ClassicBuildDraft(
        boardKey = cursor.getString(0),
        name = cursor.getString(1),
        email = cursor.getString(2),
        subject = cursor.getString(3),
        comment = cursor.getString(4),
        attachmentUri = cursor.getNullableString(5),
        deleteKey = cursor.getString(6),
        updatedAtEpochMillis = cursor.getLong(7),
        attachmentIsHandwriting = cursor.getInt(8) != 0
    )
}

internal fun ClassicSql.readWorkspace(): ClassicWorkspaceRecord = query(
    "compat_workspace",
    arrayOf("active_tab_key", "catalog_host_board_key", "main_selector_open", "catalog_selector_open", "thread_selector_open", "selector_presentation", "generation"),
    "singleton_id=1",
    null,
    null,
    null,
    null,
    "1"
).use { cursor ->
    if (!cursor.moveToFirst()) ClassicWorkspaceRecord() else ClassicWorkspaceRecord(
        activeTabKey = cursor.getNullableString(0),
        catalogHostBoardKey = cursor.getNullableString(1),
        mainSelectorOpen = cursor.getInt(2) != 0,
        catalogSelectorOpen = cursor.getInt(3) != 0,
        threadSelectorOpen = cursor.getInt(4) != 0,
        selectorPresentation = runCatching { SelectorPresentation.valueOf(cursor.getString(5)) }.getOrDefault(SelectorPresentation.ABOVE),
        generation = cursor.getLong(6)
    )
}
