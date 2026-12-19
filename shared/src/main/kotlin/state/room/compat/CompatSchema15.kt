package com.valoser.futacha.shared.state.room.compat

/**
 * 12-S1 (design part 2, 2-2): the schema change 14 -> 15, run by the opening sequence on its own connection in one
 * transaction with `PRAGMA user_version=15`, before Room opens the file (not a Room Migration). Old files cannot fail
 * it: the column UNIQUE already keeps canonical_url free of duplicates. 12-S3 (design 3-2): the history tables, empty;
 * their rows come from the per-source import afterwards. 12-S2 (design 4-2): the auto-save index tables, likewise. 12-S4
 * (design 5): the row-set tables, likewise.
 *
 * Version 15 is frozen as it is in quality/identifiers/schema.txt (schemas/15.json): a build at 15 may be on a device,
 * and such a file never runs [migration14To15] again. A later change is a new version with its own step (the owner's
 * check, 2026-12-07: the 12-S6 columns had been added to 14 -> 15 at the same version 15).
 */
internal object CompatSchema15 {
    /**
     * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §2), version 16: the AppState board list in compat_board's rows. A
     * version-15 file never has these columns, so ADD COLUMN cannot fail; the NOT NULL ones carry the DEFAULT Room's
     * schema expects. Run by Room's migration 15 -> 16 ([CompatDatabaseOpener.MIGRATION_15_16]) on a file at 15, and
     * after [migration14To15] in the same transaction on a file at 14 ([migration14To16]).
     */
    val migration15To16 = listOf(
        "ALTER TABLE compat_board ADD COLUMN compat_listed INTEGER NOT NULL DEFAULT 1",
        "ALTER TABLE compat_board ADD COLUMN app_position INTEGER",
        "ALTER TABLE compat_board ADD COLUMN app_id TEXT",
        "ALTER TABLE compat_board ADD COLUMN app_name TEXT",
        "ALTER TABLE compat_board ADD COLUMN app_url TEXT",
        "ALTER TABLE compat_board ADD COLUMN app_category TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE compat_board ADD COLUMN app_description TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE compat_board ADD COLUMN app_pinned INTEGER NOT NULL DEFAULT 0",
        "CREATE INDEX IF NOT EXISTS compat_board_listed_idx ON compat_board(compat_listed, sort_order)",
        "CREATE INDEX IF NOT EXISTS compat_board_app_position_idx ON compat_board(app_position)",
    )

    val migration14To15 = listOf(
        "CREATE UNIQUE INDEX IF NOT EXISTS compat_board_canonical_url_idx ON compat_board(canonical_url)",
        "CREATE UNIQUE INDEX IF NOT EXISTS compat_tab_canonical_url_idx ON compat_tab(canonical_url)",
    ) + com.valoser.futacha.shared.state.room.history.HistoryTables.createStatements +
        com.valoser.futacha.shared.state.room.savedthread.SavedThreadTables.createStatements +
        com.valoser.futacha.shared.state.room.rowset.RowSetTables.createStatements

    /** A file at 14 goes to 16 in one transaction: 14 -> 15 as frozen, then 15 -> 16. */
    val migration14To16 = migration14To15 + migration15To16

    /**
     * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 2-1, 7), version 17: としあき(仮)'s history columns on history_entry and
     * history_position, empty (their rows come from the import, design 5). Version 16 is frozen as recorded. Run by
     * Room's migration 16 -> 17 ([CompatDatabaseOpener.MIGRATION_16_17]) on a file at 16, and after [migration14To16]
     * in the same transaction on a file at 14 ([migration14To17]).
     */
    val migration16To17 = com.valoser.futacha.shared.state.room.history.HistoryTables.version17Statements

    /** A file at 14 goes to 17 in one transaction: 14 -> 15 -> 16 as frozen, then 16 -> 17. */
    val migration14To17 = migration14To16 + migration16To17

    /**
     * Version 18: the deletions' thread URL column (history_tombstone.thread_url), empty in the rows already there. Run by
     * Room's migration 17 -> 18 ([CompatDatabaseOpener.MIGRATION_17_18]) on a file at 17, and after [migration14To17] in
     * the same transaction on a file at 14 ([migration14To18]).
     */
    val migration17To18 = com.valoser.futacha.shared.state.room.history.HistoryTables.version18Statements

    /** A file at 14 goes to 18 in one transaction: 14 -> 17 as frozen, then 17 -> 18. */
    val migration14To18 = migration14To17 + migration17To18
}
