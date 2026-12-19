package com.valoser.futacha.shared.classic

/**
 * How a stored list read: every row ([Whole]), some rows left out ([Partial]: a row that does not decode, a repeat, a
 * row past the limit, a row changed on the way in), or not at all ([Unreadable]: not a list). The read itself says it;
 * no other function guesses it afterwards (a separate check missed repeats and rows past the limit, and the next change
 * wrote the shorter list over the stored one without keeping the old one aside).
 */
sealed interface StoredListRead<out T> {
    val items: List<T>

    data class Whole<T>(override val items: List<T>) : StoredListRead<T>

    data class Partial<T>(override val items: List<T>, val leftOut: Int) : StoredListRead<T>

    data object Unreadable : StoredListRead<Nothing> {
        override val items: List<Nothing> get() = emptyList()
    }
}

/**
 * [kept] from [rows] stored rows, of which [decoded] decoded: whole only when every row decoded and every different
 * decoded row was kept as it was. A row left out, a row changed on the way in, or a repeat of the same key with other
 * content is partial; an exact repeat dropped and a new order lose nothing.
 */
internal fun <T> storedListRead(rows: Int, decoded: List<T>, kept: List<T>): StoredListRead<T> =
    if (rows == decoded.size && kept.toSet() == decoded.toSet()) StoredListRead.Whole(kept)
    else StoredListRead.Partial(kept, leftOut = (rows - kept.size).coerceAtLeast(1))

/**
 * A new value for a stored setting, with how the value it replaces was read. The writer keeps the old value aside before
 * writing over it when its list did not read whole ([keepsOldAside]); the caller does not decide that apart from its read.
 * Every edit says which kind it is: there is no default.
 */
class StoredRewrite private constructor(
    val value: String,
    val keepsOldAside: Boolean,
    /** Why the rows of the old list may be lost, for [fromDisposable]; null otherwise. */
    val disposableBecause: String?,
) {
    companion object {
        /** [value] made from [read] of the stored list: kept aside first unless it read whole. */
        fun from(read: StoredListRead<*>, value: String): StoredRewrite =
            StoredRewrite(value, keepsOldAside = read !is StoredListRead.Whole, disposableBecause = null)

        /** [value] replaces one stored value (a count, a choice): nothing of the old one is carried into it. */
        fun replacing(value: String): StoredRewrite = StoredRewrite(value, keepsOldAside = false, disposableBecause = null)

        /**
         * [value] made from a list whose rows may be lost ([because]: read positions, a sort per board): rows that do not
         * read are dropped, not kept aside. Every use is listed in StoredRewriteArchitectureTest.
         */
        fun fromDisposable(value: String, because: String): StoredRewrite =
            StoredRewrite(value, keepsOldAside = false, disposableBecause = because)
    }
}

/** A change of one stored setting: the stored value (null when none) to its new value, or null to leave it. */
typealias StoredEdit = (String?) -> StoredRewrite?

/** ふたばー風's seen counts: a count lost marks the thread's posts as new again, nothing the person wrote is lost. */
internal const val FUTABER_SEEN_DISPOSABLE = "seen counts: a lost one shows the posts as new again"

/** ふたばー風's sort per board: a lost one shows that board in the default sort. */
internal const val FUTABER_SORT_BY_BOARD_DISPOSABLE = "a sort per board: a lost one shows the board in the default sort"

/** ふたったー風's read counts and boundaries: a lost one shows the posts as unread again. */
internal const val FTUTTER_READ_COUNTS_DISPOSABLE = "read counts: a lost one shows the posts as unread again"
