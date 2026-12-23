package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.WorkQueue

/** The writes of this mode's settings waiting and running together; one more is refused and told as a failure. */
private const val FUTABER_PREFERENCE_WRITES_MAX = 512

/** The changes of this mode's tab strip waiting and running together; one more is refused and told as a failure. */
private const val FUTABER_TAB_WRITES_MAX = 256

/**
 * The one queue of this mode's settings writes, as long as the app (as the settings are): a plain write, an edit that
 * reads a setting and writes it again, the watch rules' edits, the draft files' sweep, and the pages' own writes (the
 * viewer settings, a catalog's order, the cache search's words), one at a time in the order asked (CLAUDE.md,
 * asynchronous 2), with no lock held over the database (writing and reviewing 3).
 *
 * Before, a Mutex made for each composition held the database over every write; a recreated screen made another, and
 * the pages wrote around it, so a page's plain write could land between an edit's read and its write and be lost.
 * FutaberStoreWritesArchitectureTest keeps every settings write of the mode's screens on this queue.
 */
internal val futaberPreferenceWrites = WorkQueue("futaber-preferences", FUTABER_PREFERENCE_WRITES_MAX)

/** The one queue of this mode's tab strip changes, as long as the app: each reads the strip and writes it again. */
internal val futaberTabWrites = WorkQueue("futaber-tabs", FUTABER_TAB_WRITES_MAX)
