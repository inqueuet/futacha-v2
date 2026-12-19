package com.valoser.futacha

/**
 * Gemini 12-07 M-03: which of Play's answers and session news belong to the request [PlayAiFeatureInstaller] made
 * last. Each request has a generation; the answer to an older one (startInstall's success or failure arriving late) is
 * dropped. Until the answer names the new session, a final news ([N], FAILED or CANCELED) cannot be told apart from an
 * older session's late one, so it is held and followed only if the answer names its session.
 *
 * A session's end is final: once its final news (failed, canceled, installed) is followed, any later news of that same
 * session (an older DOWNLOADING delivered late) is dropped, so an ended install never shows as fetching again. Only a new
 * request, which gets a new session, shows progress again.
 *
 * A held final news is final too: later news of the same session before the answer (a late DOWNLOADING) never
 * replaces it, and the news [Answer.Started] gives is already taken, to be applied as it is (its session is ended by
 * then, so running it through [accepts] again dropped it and left the request "preparing").
 */
internal class AiInstallSessionTracker<N> {
    private var generation = 0
    private var activeSessionId: Int? = null
    private var awaitingSession = false
    /** Gemini 12-07 r2 R2-M10: the request failed; nothing is followed until the next one. */
    private var closed = false
    private val heldNews = LinkedHashMap<Int, Pair<N, Boolean>>()
    /** Sessions whose final news was followed; the last [MAX_ENDED_SESSIONS]. */
    private val endedSessions = LinkedHashSet<Int>()

    sealed interface Answer<out N> {
        /** The answer to an older request: nothing changes. */
        data object Stale : Answer<Nothing>
        /**
         * The current request's session; [heldNews], its news that came before the answer, already taken: apply it as it
         * is, never through [accepts] again.
         */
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
        if (held == null || sessionId in endedSessions) return Answer.Started(null)
        if (held.second) ended(sessionId)
        return Answer.Started(held.first)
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
    @Synchronized fun accepts(sessionId: Int, isFinal: Boolean, news: N): Boolean {
        if (sessionId in endedSessions) return false
        if (awaitingSession) {
            if (heldNews[sessionId]?.second != true) heldNews[sessionId] = news to isFinal
            return false
        }
        if (closed) return false
        val active = activeSessionId
        // 0: Play answered that the module is installed already, so no session of this request follows; an older
        // session's late progress no longer turns the state back to "fetching" (audit 2026-12-08 G33).
        val followed = active == null || (active != 0 && sessionId == active)
        if (followed && isFinal) ended(sessionId)
        return followed
    }

    private fun ended(sessionId: Int) {
        endedSessions += sessionId
        if (endedSessions.size > MAX_ENDED_SESSIONS) endedSessions.remove(endedSessions.first())
    }

    private companion object {
        const val MAX_ENDED_SESSIONS = 32
    }
}
