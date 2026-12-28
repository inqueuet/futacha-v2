package com.valoser.futacha.shared.network.aimoge

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a write asks the person at the moment of the tap. */
sealed interface AimogePromptRequest {
    /** May the あいもげ delete key be sent with this kind of write (J7)? A key is made when none is stored. */
    data object DeleteKeyConsent : AimogePromptRequest
    /** The app is not approved yet: offer the approval (the draft stays on screen). */
    data object Approval : AimogePromptRequest
    /** Ask before sending (an unconfirmed post under another approval and the like). */
    data class Confirm(val message: String) : AimogePromptRequest
    /** ふたボード wants its check of the person passed on [page] before a write; yes = the person says it is passed. */
    data class FutaboardCheck(val page: String) : AimogePromptRequest
}

/**
 * The questions a write asks while it waits: an あいもげ write's, and ふたボード's check of the person. One host per mode root ([com.valoser.futacha.shared.ui.aimoge.AimogeWritePromptHost])
 * shows [current] and answers it. With no host on screen (tests, the background) every question is answered "no" or
 * cancelled, whatever it asks, so nothing is sent without the person: no question takes a default answer of its own.
 * Before, the first post's close-or-delete choice and the del-or-report choice answered themselves with delete and del
 * when no host was there.
 *
 * A question is published first and the hosts are counted after ([question]): a host leaving at any moment either
 * sees the question (and answers it no as the last one goes) or is seen gone by the count. Before, the count came
 * first, and a host leaving between it and the publishing left a question no one answered, holding [one] for good.
 */
object AimogePrompts {
    private val _current = MutableStateFlow<Pair<AimogePromptRequest, CompletableDeferred<Boolean>>?>(null)
    val current: StateFlow<Pair<AimogePromptRequest, CompletableDeferred<Boolean>>?> = _current.asStateFlow()
    private val one = Mutex()
    // Hosts attach and detach from the main thread today; the count is atomic so another caller cannot break it.
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private val hostCount = kotlin.concurrent.atomics.AtomicInt(0)
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private val hosts: Int get() = hostCount.load()

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    fun attachHost() { val _ = hostCount.addAndFetch(1) }

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    fun detachHost() {
        while (true) {
            val old = hostCount.load()
            val next = (old - 1).coerceAtLeast(0)
            if (hostCount.compareAndSet(old, next)) {
                if (next == 0) answerOpenQuestionsNo()
                return
            }
        }
    }

    /**
     * Answers whatever is open with "no" (nothing is sent). The host calls this when the app locks, so a question left
     * under the lock does not hold the other あいもげ writes waiting (audit P2-L3).
     */
    fun answerOpenQuestionsNo() {
        _current.value?.second?.complete(false); _delChoice.value?.complete(null); _choice.value?.second?.complete(null)
    }

    private val _choice = MutableStateFlow<Pair<AimogeChoiceRequest, CompletableDeferred<Int?>>?>(null)
    val choice: StateFlow<Pair<AimogeChoiceRequest, CompletableDeferred<Int?>>?> = _choice.asStateFlow()

    /** One of [AimogeChoiceRequest.options] (its index), or null when cancelled or no one is there to ask. */
    suspend fun askChoice(request: AimogeChoiceRequest): Int? {
        val answer = CompletableDeferred<Int?>()
        return question(no = null, answer = answer, slot = _choice, shown = request to answer)
    }

    /** What the del button chose on あいもげ: null = cancelled, [AimogeDelChoice.Del] or a report with its reason. */
    private val _delChoice = MutableStateFlow<CompletableDeferred<AimogeDelChoice?>?>(null)
    val delChoice: StateFlow<CompletableDeferred<AimogeDelChoice?>?> = _delChoice.asStateFlow()

    /** Del or a report, or null when cancelled or no one is there to ask. */
    suspend fun askDelOrReport(): AimogeDelChoice? {
        val answer = CompletableDeferred<AimogeDelChoice?>()
        return question(no = null, answer = answer, slot = _delChoice, shown = answer)
    }

    /** Yes, or false when declined or no one is there to ask. */
    suspend fun ask(request: AimogePromptRequest): Boolean {
        val answer = CompletableDeferred<Boolean>()
        return question(no = false, answer = answer, slot = _current, shown = request to answer)
    }

    /** Test hook: a host leaves between a question's publishing and the count of the hosts. */
    @Volatile internal var aHostLeavesAfterPublishForTest: Boolean = false

    /**
     * Publishes one question at a time ([shown] in its [slot]) and waits for its answer; [no] when no host is there to
     * answer it. Nothing passed in runs under the lock: only the slot is written. The answer is
     * a CompletableDeferred the host completes once; a later completion (the host's, or [answerOpenQuestionsNo]'s) is
     * ignored.
     */
    private suspend fun <T, S : Any> question(no: T, answer: CompletableDeferred<T>, slot: MutableStateFlow<S?>, shown: S): T =
        one.withLock {
            slot.value = shown
            try {
                if (aHostLeavesAfterPublishForTest) detachHost()
                if (hosts == 0) answer.complete(no)
                answer.await()
            } finally {
                slot.value = null
            }
        }
}

/** A choice asked at the tap: a new thread's lifetime, or closing the person's own thread. */
data class AimogeChoiceRequest(
    val tag: String,
    val title: String,
    val text: String,
    val options: List<String>,
    val confirmLabel: String,
    val initial: Int = 0
)

/** The del button on あいもげ offers del (like Futaba) and the site's report (`/report`, with a reason). */
sealed interface AimogeDelChoice {
    data object Del : AimogeDelChoice
    data class Report(val reason: AimogeReportReason, val detail: String) : AimogeDelChoice
}

/**
 * Taps on poll options ([AIMOGE_POLL_LINK_PREFIX]) are answered inside the app. The repository that drew the poll
 * registers [handler]; it returns the message to show.
 */
object AimogePollLinks {
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private val registered = kotlin.concurrent.atomics.AtomicReference(emptyList<suspend (String, String) -> String>())

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private fun change(edit: (List<suspend (String, String) -> String>) -> List<suspend (String, String) -> String>) {
        while (true) {
            val old = registered.load()
            if (registered.compareAndSet(old, edit(old))) return
        }
    }

    /** The newest still-open repository's answer; a closed one never takes the link from another. */
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    var handler: (suspend (postId: String, optionId: String) -> String)?
        get() = registered.load().lastOrNull()
        set(value) = change { listOfNotNull(value) }

    fun register(handler: suspend (String, String) -> String) = change { it + handler }

    /** Removes only [handler] (by identity); the others stay. */
    fun unregister(handler: suspend (String, String) -> String) = change { list ->
        val i = list.indexOfLast { it === handler }
        if (i < 0) list else list.toMutableList().also { it.removeAt(i) }
    }

    /** The post UUID and option id of a poll link, or null for any other address. */
    fun parse(url: String): Pair<String, String>? {
        if (!url.startsWith(AIMOGE_POLL_LINK_PREFIX)) return null
        val parts = url.removePrefix(AIMOGE_POLL_LINK_PREFIX).split('/')
        if (parts.size != 2 || parts.any { it.isBlank() || it.length > 64 }) return null
        return parts[0] to parts[1]
    }
}

/** One message to show, with a number of its own: closing it closes only it. */
class AimogeNotice internal constructor(val number: Long, val text: String)

/**
 * Short messages to show after in-app あいもげ actions (a poll answer, a held post), in the order they came. Actions of
 * the app's life run side by side: each message waits its turn under a number of its own, and the dialog closes only
 * the number it shows (one text slot let a second answer replace the first before it was seen, and the first dialog's
 * close clear the second). The same text twice is two messages.
 */
object AimogeNotices {
    /** At most this many wait; past it the oldest goes (the messages only tell: what they tell of is kept elsewhere). */
    internal const val MAX_WAITING = 16

    private val numbers = java.util.concurrent.atomic.AtomicLong()
    private val waiting = MutableStateFlow<List<AimogeNotice>>(emptyList())

    /** The messages waiting to be shown, the oldest first; the host shows the first. */
    val queue: StateFlow<List<AimogeNotice>> = waiting.asStateFlow()

    fun show(text: String) {
        val notice = AimogeNotice(numbers.incrementAndGet(), text)
        waiting.update { (it + notice).takeLast(MAX_WAITING) }
    }

    /** Closes the message [number], and only it: a message come since stays. */
    fun close(number: Long) {
        waiting.update { list -> list.filterNot { it.number == number } }
    }

    /** A test's start: nothing waits. */
    @androidx.annotation.VisibleForTesting
    fun closeAll() { waiting.value = emptyList() }
}

/** Answers an in-app あいもげ link (a poll option, a page); false for every other address, which the launcher opens. */
fun handleAimogeInternalLink(url: String): Boolean {
    AimogePage.of(url)?.let { AimogePages.show(it); return true }
    val (postId, optionId) = AimogePollLinks.parse(url) ?: return false
    val handler = AimogePollLinks.handler
    if (handler == null) {
        AimogeNotices.show(AIMOGE_POLL_UNAVAILABLE_MESSAGE)
        return true
    }
    AimogeWriteRegistry.appScope.launch {
        val text = try { handler(postId, optionId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { AIMOGE_POLL_UNAVAILABLE_MESSAGE }
        AimogeNotices.show(text)
    }
    return true
}

const val AIMOGE_POLL_UNAVAILABLE_MESSAGE = "アンケートに答えられませんでした。スレを読み直してからお試しください"
