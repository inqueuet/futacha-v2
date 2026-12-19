package com.valoser.futacha

import com.valoser.futacha.compat.PendingThreadNavigation
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ModeSwitchRecoveryException

/**
 * The durable thread link a mode switch hands to the target profile. The new
 * Activity opens it and registers its board without asking again, so a link
 * may stay stored only while that switch can still complete (M-6): a failed
 * switch removes the link it stored, and a switch without a link removes one
 * left behind earlier, instead of opening it at some later switch. Each ask has a number, and only that ask is ever
 * removed: never a later one of the same thread, nor one kept for another mode.
 * When the failed switch could not be rolled back, its journal stays and the
 * next launch completes the switch to the target (M4-2), so the link is kept
 * for that launch to open.
 */
internal class ProfileSwitchThreadNavigation(
    private val ask: suspend (url: String, target: ExperienceProfile) -> PendingThreadNavigation,
    private val save: suspend (PendingThreadNavigation) -> Unit,
    /** Removes the given ask only while it is the one kept; null removes whatever is kept. */
    private val clear: suspend (PendingThreadNavigation?) -> Unit,
) {
    /** The ask this switch numbered (one switch, one instance): kept even when saving it failed part way. */
    private var asked: PendingThreadNavigation? = null

    suspend fun beforeSwitch(threadUrl: String?, target: ExperienceProfile) {
        if (threadUrl == null) {
            clear(null)
            return
        }
        val request = ask(threadUrl, target)
        asked = request
        save(request)
    }

    suspend fun afterFailedSwitch(failure: Throwable? = null) {
        val request = asked ?: return
        if (!willCompleteOnNextLaunch(failure)) clear(request)
    }

    /**
     * The coordinator records a failed rollback as suppressed on the failure.
     * A [ModeSwitchRecoveryException] instead means an earlier journal could
     * not be finished; this switch never started, so its link is removed.
     */
    private fun willCompleteOnNextLaunch(failure: Throwable?): Boolean =
        failure != null && failure !is ModeSwitchRecoveryException && failure.suppressed.isNotEmpty()
}

/** True when [consumed] (the link the screen opened) is the link of [request], as the screen was given it. */
internal fun threadRequestOpenedBy(request: PendingThreadNavigation, consumed: String): Boolean =
    request.url.boundedPlatformDeepLinkOrNull() == consumed
