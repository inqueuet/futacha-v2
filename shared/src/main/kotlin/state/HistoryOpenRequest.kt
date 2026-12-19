package com.valoser.futacha.shared.state

/**
 * A person's open of a thread (or a reopen: a tab they closed and restore, a tab shown in としあき(仮)), taken the moment
 * they asked for it: the tap, the button, the screen's first frame. Only the history store makes one
 * ([AppStateStore.askHistoryOpen], [AppStateStore.askHistoryReopen]); its one implementation is private to the store's history operations, and a
 * structural test fails any other. A write of the open carries it, so a deletion or a clear made after the person asked
 * wins over the write, however late it lands, and an open asked for one thread cannot write another.
 *
 * There is no way to write an open without one: the old optional number let two callers leave it out.
 */
sealed interface HistoryOpenRequest

/** What became of an open's write. */
sealed interface HistoryOpenOutcome {
    /** The row is on disk (new, or the one there updated); the other modes are told it was opened. */
    data object Saved : HistoryOpenOutcome

    /** The row, or the whole history, was deleted after the person asked: the deletion stands, nothing was written. */
    data object DeletedSince : HistoryOpenOutcome

    /** The request was asked for another thread than the row: nothing was written. */
    data object OtherThread : HistoryOpenOutcome

    /**
     * Nothing was written: the row has no usable identity, the history could not be read, or the write failed (told
     * through [AppStateStore.lastStorageError]). The other modes are not told it was opened.
     */
    data object NotSaved : HistoryOpenOutcome
}
