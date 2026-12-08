package com.valoser.futacha

/**
 * Gemini 12-07 M-03: which of Play's answers and session news belong to the request [PlayAiFeatureInstaller] made
 * last. Each request has a generation; the answer to an older one (startInstall's success or failure arriving late) is
 * dropped. Until the answer names the new session, a final news ([N], FAILED or CANCELED) cannot be told apart from an
 * older session's late one, so it is held and followed only if the answer names its session.
 */
internal class AiInstallSessionTracker<N> {
    private var generation = 0
    private var activeSessionId: Int? = null
    private var awaitingSession = false
    /** Gemini 12-07 r2 R2-M10: the request failed; nothing is followed until the next one. */
    private var closed = false
    private val heldNews = LinkedHashMap<Int, N>()

    sealed interface Answer<out N> {
        /** The answer to an older request: nothing changes. */
        data object Stale : Answer<Nothing>
        /** The current request's session; [heldNews], its final news that came before the answer, to follow now. */
        data class Started<N>(val heldNews: N?) : Answer<N>
    }

    /** A new request: its generation, which its answer brings back. */
    @Synchronized fun newRequest(): Int {
        generation++
        activeSessionId = null
        awaitingSession = true
        closed = false
        heldNews.clear()
        return generation
    }

    @Synchronized fun started(requestGeneration: Int, sessionId: Int): Answer<N> {
        if (requestGeneration != generation) return Answer.Stale
        awaitingSession = false
        activeSessionId = sessionId
        val held = heldNews.remove(sessionId)
        heldNews.clear()
        return Answer.Started(held)
    }

    /** Whether startInstall's failure for [requestGeneration] is the current request's. */
    @Synchronized fun failed(requestGeneration: Int): Boolean {
        if (requestGeneration != generation) return false
        awaitingSession = false
        closed = true
        heldNews.clear()
        return true
    }

    /**
     * Whether [news] of [sessionId] is followed now. Gemini 12-07 r2 R2-M10: before the answer no news is followed (an
     * older session's confirmation request or progress passed): the latest of each session is held, and the answer's
     * own session's is followed then. After a failed request none is.
     */
    @Suppress("UNUSED_PARAMETER")
    @Synchronized fun accepts(sessionId: Int, isFinal: Boolean, news: N): Boolean {
        if (awaitingSession) {
            heldNews[sessionId] = news
            return false
        }
        if (closed) return false
        val active = activeSessionId
        // 0: Play answered that the module is installed already, so no session of this request follows; an older
        // session's late progress no longer turns the state back to "fetching" (audit 2026-12-08 G33).
        return active == null || (active != 0 && sessionId == active)
    }
}
