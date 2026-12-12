package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.classic.shared.SharedBoardSide
import kotlinx.coroutines.flow.Flow

/**
 * The board passes of a compatibility store whose boards were imported into its table (12-S6, design part 2 §3-3):
 * the side the screen sets, a mode switch's pass, and the hold a restore takes. Compat code reaches the Android store
 * through this, not by naming its class (stage 7: no package cycle between compat and the store's package).
 */
internal interface ClassicBoardPassHost {
    /** The store's own passes that failed, told as the screen's collectors told theirs. */
    val boardPassFailures: Flow<Throwable>

    /** Sets [side] for [owner]; null clears it while [owner] still holds it. */
    suspend fun setBoardSide(side: SharedBoardSide?, owner: Any)

    /** One pass of [side] now (a mode switch's pass of the side being left). */
    suspend fun runBoardPass(side: SharedBoardSide)

    /** Holds the store's passes for a restore; each begin is paired with one [endRestoreHold]. */
    suspend fun beginRestoreHold()

    /** Ends one hold; the last end runs the held pass of the side in use once. */
    suspend fun endRestoreHold()
}
