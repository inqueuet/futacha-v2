package com.valoser.futacha.shared.model

import androidx.compose.runtime.Stable
import com.valoser.futacha.shared.site.AimogeAvailability

/**
 * What was worked out from one history row's address, kept with the row so it is worked out once.
 *
 * Every change of the history publishes a list in which one row is new and the others (up to 20,000) are the same
 * objects, and each reader went over all of them reading every address again with regular expressions: opening one
 * thread took 0.9 to 1.9 GB of short-lived memory on a full history, on phones whose limit is 256 MB. A reader of rows
 * asks here (`HistoryRowAddressArchitectureTest`).
 *
 * - Lives as long as its row and is not part of it: not compared, copied or written out. A changed row starts empty.
 * - Any thread may ask. Nothing is locked: two that ask at once may both work it out, and both get the same answer.
 * - An answer made while あいもげ was on is not used while it is off, nor the other way.
 */
@Stable
internal class HistoryRowMemo {
    private class Held<T>(val under: Any?, val sitesEnabled: Boolean, val value: T)

    @Volatile private var threadUrl: Held<String?>? = null
    @Volatile private var threadKey: Held<String?>? = null
    @Volatile private var boardKey: Held<String?>? = null
    @Volatile private var registeredUrl: Held<String?>? = null
    @Volatile private var identityBoard: Held<String>? = null
    @Volatile private var classicPlace: Held<ClassicPlace?>? = null

    /** Where としあき(仮)'s history puts the row. */
    class ClassicPlace(val boardKey: String, val threadNo: String)

    /** The thread the row names ([historyThreadUrl]). */
    fun threadUrl(make: () -> String?): String? = read(threadUrl, null, { threadUrl = it }, make)

    /** The key the histories are compared by. */
    fun threadKey(make: () -> String?): String? = read(threadKey, null, { threadKey = it }, make)

    /** The board the row's address names. */
    fun boardKey(make: () -> String?): String? = read(boardKey, null, { boardKey = it }, make)

    /** The thread's address on the board registered in [boards]: kept for that very list, the last one asked with. */
    fun registeredUrl(boards: List<BoardSummary>, make: () -> String?): String? = read(registeredUrl, boards, { registeredUrl = it }, make)

    /** The board part of the row's identity, asked only for a row without a board id. */
    fun identityBoard(make: () -> String): String = read(identityBoard, null, { identityBoard = it }, make)

    fun classicPlace(make: () -> ClassicPlace?): ClassicPlace? = read(classicPlace, null, { classicPlace = it }, make)

    private inline fun <T> read(held: Held<T>?, under: Any?, keep: (Held<T>) -> Unit, make: () -> T): T {
        val sitesEnabled = AimogeAvailability.sitesEnabled
        if (held != null && held.under === under && held.sitesEnabled == sitesEnabled) return held.value
        return make().also { keep(Held(under, sitesEnabled, it)) }
    }
}
