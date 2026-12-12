package com.valoser.futacha.shared.state.classicstore

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.withOfficialHttps

// Board and toolbar rows of the store. Split out of AndroidCompatibilityStore; the store calls
// them inside its transactions.

internal fun ClassicSql.readToolbarItems(surface: ClassicToolbarSurface): List<ClassicToolbarItem> = query(
    "compat_toolbar",
    arrayOf("command_key", "position", "active"),
    "surface=?",
    arrayOf(surface.name),
    null,
    null,
    "position ASC"
).use { cursor ->
    buildList {
        while (cursor.moveToNext()) {
            add(classicToolbarItemFromColumn(cursor.getString(0), cursor.getInt(1), cursor.getInt(2)))
        }
    }
}

internal fun ClassicSql.insertBoardIfMissing(board: ClassicBoard): Boolean {
    val values = board.toValues()
    return insertWithOnConflict("compat_board", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
}

internal fun ClassicSql.replaceToolbar(
    surface: ClassicToolbarSurface,
    items: List<ClassicToolbarItem>
) {
    delete("compat_toolbar", "surface=?", arrayOf(surface.name))
    items.forEach { item ->
        insertOrThrow(
            "compat_toolbar",
            null,
            ContentValues().apply {
                put("surface", surface.name)
                put("command_key", item.key)
                put("position", item.position)
                put("active", item.toolbarColumn())
            }
        )
    }
}

internal fun ClassicBoard.toValues() = ContentValues().apply {
    put("board_key", key)
    put("name", name)
    put("canonical_url", canonicalUrl)
    // Every board write keeps a 2chan board's address on https (L100).
    put("original_url", withOfficialHttps().originalUrl)
    put("sort_order", sortOrder)
}

internal fun ClassicSql.readNgRuleIdsScopedToRemovedBoard(boardKey: String, boardThreadKeys: Set<String>): List<String> =
    query("compat_ng_rule", arrayOf("rule_id", "kind", "scope_key"), null, null, null, null, null).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val ruleId = cursor.getString(0) ?: continue
                val scope = cursor.getString(2) ?: continue
                val kind = runCatching { ClassicNgKind.valueOf(cursor.getString(1)) }.getOrNull()
                if (com.valoser.futacha.shared.classic.isCompatNgScopedToRemovedBoard(kind, scope, boardKey, boardThreadKeys)) add(ruleId)
            }
        }
    }

/**
 * compat_toolbar.active keeps 18-20's three values: 1 on the toolbar, 0 in the
 * その他 menu, 2 hidden. Older builds read 2 as "on the toolbar".
 */
internal fun classicToolbarItemFromColumn(key: String, position: Int, value: Int) =
    ClassicToolbarItem(key, position, active = value == 1, hidden = value == 2)

internal fun ClassicToolbarItem.toolbarColumn(): Int = when {
    active -> 1
    hidden -> 2
    else -> 0
}
