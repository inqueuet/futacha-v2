package com.valoser.futacha.wear.sync

/**
 * Numbers the requests of one kind so an answer is applied only when no newer request has been made since (audit
 * 84). Not thread-safe: use from the main thread, where the Data Layer delivers listener callbacks and task results.
 */
internal class LatestOnly {
    private var latest = 0L

    /** Starts a request and returns its number. */
    fun begin(): Long = ++latest

    /** The number of the latest request so far, to check an answer started before any of the next ones. */
    fun current(): Long = latest

    fun isCurrent(request: Long): Boolean = request == latest
}
