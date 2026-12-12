package com.valoser.futacha.shared.state.classicstore

import android.content.ContentValues
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicWorkspaceRecord
import com.valoser.futacha.shared.classic.SelectorPresentation

// Tab, closed-tab, tab-view, draft and workspace rows of the store. Split out of AndroidCompatibilityStore; the store calls
// them inside its transactions.

internal fun ClassicSql.deleteTabAndRetainSnapshot(tabKey: String) {
    removeThreadSnapshotAccess(tabKey)
    delete("compat_tab", "tab_key=?", arrayOf(tabKey))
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
