@file:MustUseReturnValues

package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.AnswerNotGivenException
import com.valoser.futacha.shared.util.ServiceCalls
import com.valoser.futacha.shared.util.launchAnswering
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * Every request to Futaba (2chan.net) — reads, pictures, the posting form and the post itself —
 * goes out as the device's own web browser: one User-Agent (the system WebView's) and the
 * headers a browser sends. The app used to send a desktop Chrome for reads, the phone's
 * browser for posts and the HTTP library's own name for pictures, all under one cookie.
 * Without a browser (the desktop app) the requests keep the values their callers set.
 *
 * The browser answers on the main thread, which may be busy or stuck. The value is asked once and kept; one ask at a
 * time is shared by every caller without a lock (it was asked under a Mutex, so every caller waited, without a limit,
 * on the main thread's answer). Each caller waits at most [USER_AGENT_TIMEOUT_MILLIS] and then goes on without it
 * (requests keep their own value; a post is not sent). The work on the main thread cannot be stopped once it runs:
 * [ServiceCalls] keeps at most one such ask not ended, and refuses another at once until it ends. An answer that comes
 * after the browser was replaced is not kept.
 */
internal object FutabaBrowserIdentity {
    private class State(val browser: PostingBrowser?, val cached: String?, val asking: CompletableDeferred<String?>?)

    private val state = AtomicReference(State(null, null, null))
    private val calls = ServiceCalls("browser-user-agent", maxUnanswered = 1)
    private val asks = CoroutineScope(SupervisorJob() + CoroutineName("browser-user-agent") + Dispatchers.Default)

    fun register(browser: PostingBrowser) {
        while (true) {
            val seen = state.get()
            if (seen.browser != null || state.compareAndSet(seen, State(browser, null, null))) return
        }
    }

    /** The browser's User-Agent, asked once; null without a browser, or when it did not answer in time. */
    suspend fun userAgent(): String? {
        state.get().cached?.let { return it }
        return withTimeoutOrNull(USER_AGENT_TIMEOUT_MILLIS) {
            sharedAsk()?.let { ask ->
                try {
                    ask.await()
                } catch (@Suppress("SwallowedException") notGiven: AnswerNotGivenException) {
                    // The ask was cancelled (its scope ended): no User-Agent this time, as when it answers none.
                    null
                }
            }
        }
    }

    /**
     * [browser]'s User-Agent for a post: the shared value when it is the registered browser, else asked of it with the
     * same deadline. A failure (no answer in time included) is told: a post is not sent as anything else.
     */
    suspend fun userAgentFor(browser: PostingBrowser): Result<String> {
        val current = state.get()
        if (current.browser === browser) {
            return userAgent()?.let { Result.success(it) }
                ?: Result.failure(ServiceUnavailableUserAgentException())
        }
        return calls.call(USER_AGENT_TIMEOUT_MILLIS) { browser.userAgent() }
            .mapCatching { checkNotNull(it.takeIf(::usable)) { "the browser gave no usable User-Agent" } }
    }

    /**
     * [userAgent] for an OkHttp interceptor, which runs on an OkHttp thread and cannot suspend: that thread waits at
     * most the same deadline. On the main thread itself only the kept value is returned (waiting there would deadlock).
     */
    fun userAgentBlocking(): String? {
        val current = state.get()
        current.cached?.let { return it }
        if (current.browser == null) return null
        if (isMainThread()) return null
        return kotlinx.coroutines.runBlocking { withTimeoutOrNull(USER_AGENT_TIMEOUT_MILLIS) { userAgent() } }
    }

    /** The ask in flight, or a new one; null without a browser. */
    private fun sharedAsk(): CompletableDeferred<String?>? {
        while (true) {
            val seen = state.get()
            seen.cached?.let { return CompletableDeferred(it) }
            val browser = seen.browser ?: return null
            seen.asking?.takeIf { !it.isCompleted }?.let { return it }
            val made = CompletableDeferred<String?>()
            if (!state.compareAndSet(seen, State(browser, null, made))) continue
            // Answered however it ends: a cancelled ask is told to its waiters (as no User-Agent), never left open.
            val _ = asks.launchAnswering(made) {
                val answer = calls.call(USER_AGENT_TIMEOUT_MILLIS) { browser.userAgent() }.getOrNull()?.takeIf(::usable)
                keep(made, answer)
                answer
            }
            return made
        }
    }

    /** Keeps [answer] only while [ask] is still the state's own ask: a reset or a new browser since then wins. */
    private fun keep(ask: CompletableDeferred<String?>, answer: String?) {
        while (true) {
            val seen = state.get()
            if (seen.asking !== ask) return
            if (state.compareAndSet(seen, State(seen.browser, answer, null))) return
        }
    }

    private fun usable(agent: String): Boolean = agent.isNotBlank() && '\n' !in agent && '\r' !in agent

    private fun isMainThread(): Boolean = runCatching {
        android.os.Looper.getMainLooper()?.thread === Thread.currentThread()
    }.getOrDefault(false)

    internal fun resetForTest(browser: PostingBrowser? = null) {
        state.set(State(browser, null, null))
    }

    internal fun unansweredForTest(): Int = calls.unanswered()
}

/** How long a caller waits for the browser's User-Agent. */
internal const val USER_AGENT_TIMEOUT_MILLIS = 5_000L

/** The browser did not give its User-Agent in time: a post is not sent as anything else. */
internal class ServiceUnavailableUserAgentException : java.io.IOException("ブラウザーの情報を時間内に取得できませんでした")

internal fun isFutabaHost(host: String): Boolean {
    val h = host.lowercase().trimEnd('.')
    return h == "2chan.net" || h.endsWith(".2chan.net")
}

internal const val FUTABA_BROWSER_ACCEPT_LANGUAGE = "ja-JP,ja;q=0.9,en-US;q=0.8,en;q=0.7"
