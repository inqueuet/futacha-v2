package com.valoser.futacha.shared.ui.board.thread

/**
 * Which answer of several loads of one thread may be put on the screen. Loads may run side by side (a refresh by hand,
 * the reading waiting for new posts): one that began earlier never replaces what a later one put there, and one that
 * began later but failed takes nothing away from the earlier one, which is still put there when it comes.
 *
 * It lives as long as the page it guards. Used from the main thread only: [adopt] and the write it allows are one step.
 */
internal class PageAdoption {
    /** One load, from the moment it was asked for. */
    class Ticket internal constructor(internal val holder: PageAdoption, internal val number: Long)

    private var begun = 0L
    private var adopted = 0L

    fun begin(): Ticket = Ticket(this, ++begun)

    /** True when the answer of [ticket] goes on the screen now; what began before it no longer will. */
    fun adopt(ticket: Ticket): Boolean {
        if (ticket.holder !== this || ticket.number <= adopted) return false
        adopted = ticket.number
        return true
    }

    /** True when a load begun after [ticket] is already on the screen: nothing of [ticket] is told there any more. */
    fun overtaken(ticket: Ticket): Boolean = ticket.holder !== this || ticket.number < adopted
}
