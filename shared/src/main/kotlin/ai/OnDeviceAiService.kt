@file:MustUseReturnValues

package com.valoser.futacha.shared.ai


import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.classic.WithheldPosts
import com.valoser.futacha.shared.model.Post
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.google.common.util.concurrent.MoreExecutors
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.SummarizerOptions
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import com.valoser.futacha.shared.util.ServiceCalls
import com.valoser.futacha.shared.util.ServiceNotAnsweredInTimeException
import com.valoser.futacha.shared.util.ServiceNotAnsweringException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class AiAvailability(
    val isAvailable: Boolean,
    val unavailableReason: String? = null,
    val supportsThreadSummary: Boolean = false,
    val supportsPostModeration: Boolean = false,
    val providerLabel: String = "端末AI",
    val isDownloadInProgress: Boolean = false,
    val downloadedBytes: Long? = null,
    val downloadTotalBytes: Long? = null,
    val isExternalService: Boolean = false,
    val summaryProviderLabel: String = providerLabel,
    val moderationProviderLabel: String = providerLabel,
    val externalSummary: Boolean = false,
    val externalModeration: Boolean = false,
    /** A device model can be downloaded; only [OnDeviceAiService.downloadModel] starts it (UI-03). */
    val isModelDownloadable: Boolean = false
) {
    val downloadProgress: Float?
        get() {
            val downloaded = downloadedBytes ?: return null
            val total = downloadTotalBytes ?: return null
            if (total <= 0L) return null
            return (downloaded.toDouble() / total.toDouble()).coerceIn(0.0, 1.0).toFloat()
        }
}

/**
 * The posts a summary may read: what the screen shows, each body with its hidden text marked. Made only by [of], with the
 * posts the screen hides (NG words, the shared rules, look-alike pictures, the hidden deleted rows), so a whole thread
 * cannot be given to a summary by mistake. Whoever does not know yet what is hidden has no [WithheldPosts], and waits.
 */
class ShownPosts private constructor(val posts: List<Post>) {
    /** Equal when a summary would read the same: votes, pictures and dates do not make another summary. */
    override fun equals(other: Any?): Boolean = this === other || other is ShownPosts && posts.size == other.posts.size &&
        posts.indices.all { at -> posts[at].let { mine -> other.posts[at].let { mine.id == it.id && mine.subject == it.subject && mine.messageHtml == it.messageHtml && mine.isDeleted == it.isDeleted } } }

    override fun hashCode(): Int = posts.fold(posts.size) { hash, post -> hash * 31 + post.id.hashCode() }

    companion object {
        fun of(posts: List<Post>, withheld: WithheldPosts): ShownPosts = ShownPosts(posts.mapNotNull { post ->
            if (post.id in withheld) null
            else post.copy(messageHtml = postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN))
        })

        /** In the AI's own process: the posts another process sent, which were made by [of] there. */
        internal fun received(posts: List<Post>): ShownPosts = ShownPosts(posts)
    }
}

data class ThreadSummaryInput(
    val threadId: String,
    val title: String?,
    val shown: ShownPosts,
    val sourceKey: String = threadId,
    val isTruncated: Boolean = false
) {
    val posts: List<Post> get() = shown.posts
}

@Serializable
data class ThreadSummary(
    val headline: String,
    val bullets: List<String>,
    val providerLabel: String
)

data class PostModerationInput(
    val threadId: String,
    val posts: List<Post>,
    val contextText: String = ""
)

@Serializable
data class PostModerationResult(
    val postId: String,
    val shouldHide: Boolean,
    val reason: String? = null,
    val confidence: Float = 0f,
    val isComplete: Boolean = true
)

interface OnDeviceAiService {
    val isExternalService: Boolean get() = false
    val externalSummary: Boolean get() = isExternalService
    val externalModeration: Boolean get() = isExternalService
    val hybridModeration: Boolean get() = false
    val automaticallyHideModeratedPosts: Boolean get() = true
    val configurationKey: String get() = "device"
    fun observeAvailability(): Flow<AiAvailability> = flow {
        emit(getAvailability())
    }

    suspend fun getAvailability(): AiAvailability
    /**
     * Downloads the missing device models, emitting progress and the final availability last.
     * Called only from the user's download button (UI-03, owner decision 2026-12-06); nothing
     * else may start a download. Services without a device model emit nothing.
     */
    fun downloadModel(): Flow<AiAvailability> = emptyFlow()
    suspend fun summarizeThread(input: ThreadSummaryInput): Result<ThreadSummary>
    suspend fun classifyPosts(input: PostModerationInput): Result<List<PostModerationResult>>
    suspend fun classifyPosts(input: PostModerationInput, onPartialResult: (List<PostModerationResult>) -> Unit): Result<List<PostModerationResult>> =
        classifyPosts(input)
    fun cancelActiveRequests() = Unit
    fun close() = Unit
}

private const val AICORE_PACKAGE = "com.google.android.aicore"
private const val AI_STATUS_TIMEOUT_MILLIS = 10_000L
private const val AI_SUMMARY_INFERENCE_TIMEOUT_MILLIS = 35_000L
private const val AI_POST_MODERATION_TIMEOUT_MILLIS = 35_000L
private const val AI_REMOTE_REQUEST_TIMEOUT_MILLIS = 180_000L
private const val AI_REMOTE_AVAILABILITY_TIMEOUT_MILLIS = 90_000L
private const val AI_REMOTE_DOWNLOAD_TIMEOUT_MILLIS = 15 * 60 * 1_000L
private const val AI_REMOTE_SERVICE_IDLE_UNBIND_MILLIS = 10_000L

private const val MSG_SUMMARIZE_THREAD = 1
private const val MSG_CLASSIFY_POSTS = 2
private const val MSG_CHECK_AVAILABILITY = 3
private const val MSG_CANCEL_REQUEST = 4
private const val KEY_REQUEST_ID = "request_id"
private const val KEY_RESPONSE_FINAL = "response_final"
private const val KEY_START_DOWNLOAD = "start_download"
private const val KEY_THREAD_ID = "thread_id"
private const val KEY_THREAD_TITLE = "thread_title"
private const val KEY_MODERATION_SOURCE = "moderation_source"
private const val KEY_POST_IDS = "post_ids"
private const val KEY_POST_SUBJECTS = "post_subjects"
private const val KEY_POST_MESSAGES = "post_messages"
private const val KEY_SUCCESS = "success"
private const val KEY_ERROR = "error"
private const val KEY_SUMMARY_HEADLINE = "summary_headline"
private const val KEY_SUMMARY_BULLETS = "summary_bullets"
private const val KEY_PROVIDER_LABEL = "provider_label"
private const val KEY_MODERATION_IDS = "moderation_ids"
private const val KEY_MODERATION_HIDE = "moderation_hide"
private const val KEY_MODERATION_REASONS = "moderation_reasons"
private const val KEY_MODERATION_CONFIDENCES = "moderation_confidences"
private const val KEY_AVAILABILITY_AVAILABLE = "availability_available"
private const val KEY_AVAILABILITY_REASON = "availability_reason"
private const val KEY_AVAILABILITY_SUMMARY = "availability_summary"
private const val KEY_AVAILABILITY_MODERATION = "availability_moderation"
private const val KEY_AVAILABILITY_PROVIDER = "availability_provider"
private const val KEY_AVAILABILITY_DOWNLOADING = "availability_downloading"
private const val KEY_AVAILABILITY_DOWNLOADABLE = "availability_downloadable"
private const val KEY_AVAILABILITY_DOWNLOADED = "availability_downloaded"
private const val KEY_AVAILABILITY_TOTAL = "availability_total"

private const val AI_IPC_SUMMARY_MAX_POSTS = 80
private const val AI_IPC_MAX_MESSAGE_CHARS = 500
private const val AI_IPC_SUMMARY_MAX_MESSAGE_CHARS = 10_000
private const val AI_IPC_SUMMARY_MAX_TOTAL_MESSAGE_CHARS = 10_000

private val aiRequestIds = AtomicInteger(1)
private val aiRemoteServiceSession = AndroidAiRemoteServiceSession()
/** The running user-started model download's latest progress (UI-03); null when none runs. */
private val activeGeminiNanoDownload = MutableStateFlow<AiAvailability?>(null)

fun createOnDeviceAiService(platformContext: Context? = null): OnDeviceAiService {
    return AndroidOnDeviceAiService(platformContext)
}

private class AndroidOnDeviceAiService(
    context: Context?
) : OnDeviceAiService {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context? = context?.applicationContext
    override fun observeAvailability(): Flow<AiAvailability> = channelFlow {
        val appContext = context?.applicationContext
        if (appContext == null) {
            send(
                AiAvailability(
                    isAvailable = false,
                    unavailableReason = "Android Context がないため端末AIを確認できません。",
                    providerLabel = "Gemini Nano"
                )
            )
            return@channelFlow
        }
        // P12-08: follow a running download to its end (it sent one frame and stopped), then check afresh.
        if (activeGeminiNanoDownload.value != null) followRunningModelDownload(activeGeminiNanoDownload) { send(it) }
        send(
            AiAvailability(
                isAvailable = false,
                unavailableReason = "Gemini Nano の状態を確認中です。",
                providerLabel = "Gemini Nano"
            )
        )

        val availability = requestRemoteAvailability(
            context = appContext,
            startDownloadIfNeeded = false,
            onProgress = { trySend(it) },
            owner = this@AndroidOnDeviceAiService
        )
        if (availability == null) {
            send(
                AiAvailability(
                    isAvailable = false,
                    unavailableReason = "Gemini Nano のモデル準備がタイムアウトしました。",
                    providerLabel = "Gemini Nano"
                )
            )
            return@channelFlow
        }
        send(availability)
    }

    override suspend fun getAvailability(): AiAvailability {
        val appContext = context?.applicationContext ?: return AiAvailability(
            isAvailable = false,
            unavailableReason = "Android Context がないため端末AIを確認できません。",
            providerLabel = "Gemini Nano"
        )
        // A download holds the worker for minutes: report its progress instead of queueing behind it.
        activeGeminiNanoDownload.value?.let { return it }
        return requestRemoteAvailability(
            context = appContext,
            startDownloadIfNeeded = false,
            onProgress = null,
            owner = this
        ) ?: AiAvailability(
            isAvailable = false,
            unavailableReason = "Gemini Nano の状態確認がタイムアウトしました。",
            providerLabel = "Gemini Nano"
        )
    }

    /**
     * The only call that asks the worker to download (UI-03, owner decision 2026-12-06): the
     * futacha mode's download button. Its own owner, so leaving a thread
     * ([cancelActiveRequests]) does not cancel the download.
     */
    override fun downloadModel(): Flow<AiAvailability> = channelFlow {
        val appContext = context?.applicationContext
        if (appContext == null) {
            send(AiAvailability(false, "Android Context がないため端末AIを確認できません。", providerLabel = "Gemini Nano"))
            return@channelFlow
        }
        val starting = AiAvailability(
            isAvailable = false,
            unavailableReason = "Gemini Nano のモデルのダウンロードを開始しています。",
            providerLabel = "Gemini Nano",
            isDownloadInProgress = true
        )
        if (!activeGeminiNanoDownload.compareAndSet(null, starting)) {
            send(AiAvailability(false, "Gemini Nano のモデルは別の画面でダウンロード中です。", providerLabel = "Gemini Nano", isDownloadInProgress = true))
            return@channelFlow
        }
        try {
            send(starting)
            val result = requestRemoteAvailability(
                context = appContext,
                startDownloadIfNeeded = true,
                onProgress = { progress ->
                    if (progress.isDownloadInProgress) activeGeminiNanoDownload.value = progress
                    trySend(progress)
                },
                owner = downloadOwner
            )
            // F-2: the client's deadline ended first; AICore may still be downloading - follow it instead of failing.
            send(
                result ?: followGeminiNanoDownloadAfterTimeout(
                    check = { requestRemoteAvailability(appContext, startDownloadIfNeeded = false, onProgress = null, owner = downloadOwner) },
                    send = { progress ->
                        activeGeminiNanoDownload.value = progress
                        send(progress)
                    }
                )
            )
        } finally {
            activeGeminiNanoDownload.value = null
        }
    }

    private val downloadOwner = Any()

    override suspend fun summarizeThread(input: ThreadSummaryInput): Result<ThreadSummary> = com.valoser.futacha.shared.util.resultCatching {
        val appContext = context?.applicationContext
            ?: return Result.failure(IllegalStateException("Android Context is not available"))
        requestRemoteThreadSummary(appContext, input, owner = this@AndroidOnDeviceAiService)?.let {
            return it
        }
        return withContext(AppDispatchers.parsing) {
            Result.success(buildFallbackThreadSummary(input, providerLabel = "Gemini Nano"))
        }
    }

    override suspend fun classifyPosts(input: PostModerationInput): Result<List<PostModerationResult>> = withContext(AppDispatchers.io) { com.valoser.futacha.shared.util.resultCatching {
        val appContext = context?.applicationContext
        if (appContext != null) {
            // A worker timeout/disconnect is a failure, not "no decisions": callers retry
            // failures but treat an empty success as answered.
            return@withContext requestRemotePostModeration(appContext, input, owner = this@AndroidOnDeviceAiService)
                ?: Result.failure(IllegalStateException("Gemini Nano の荒らし判定がタイムアウトしました。"))
        }
        Result.success(emptyList())
    }}

    override fun cancelActiveRequests() {
        // Only this service's own request: other screens share the worker session.
        aiRemoteServiceSession.cancelActiveRequests(owner = this)
    }
}

class AndroidAiWorkerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requestJobs = ConcurrentHashMap<Int, Job>()
    private val incomingMessenger = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            when (message.what) {
                MSG_CHECK_AVAILABILITY -> {
                    val replyTo = message.replyTo
                    val requestId = message.data.getInt(KEY_REQUEST_ID)
                    val startDownloadIfNeeded = message.data.getBoolean(KEY_START_DOWNLOAD)
                    launchRequest(requestId) {
                        sendReply(
                            replyTo,
                            AiAvailability(
                                isAvailable = false,
                                unavailableReason = "Gemini Nano / AICore を起動中です。",
                                providerLabel = "Gemini Nano"
                            ).toAvailabilityBundle(requestId, isFinal = false)
                        )
                        val result = performAvailabilityCheck(
                            appContext = applicationContext,
                            startDownloadIfNeeded = startDownloadIfNeeded,
                            onProgress = { availability ->
                                sendReply(replyTo, availability.toAvailabilityBundle(requestId, isFinal = false))
                            }
                        )
                        sendReply(replyTo, result.toAvailabilityBundle(requestId, isFinal = true))
                    }
                    true
                }
                MSG_SUMMARIZE_THREAD -> {
                    val request = message.data.toThreadSummaryInput()
                    val replyTo = message.replyTo
                    val requestId = message.data.getInt(KEY_REQUEST_ID)
                    launchRequest(requestId) {
                        val result = performLocalThreadSummary(applicationContext, request)
                        sendReply(replyTo, result.toSummaryBundle(requestId))
                    }
                    true
                }
                MSG_CLASSIFY_POSTS -> {
                    val request = message.data.getString(KEY_MODERATION_SOURCE).orEmpty()
                    val replyTo = message.replyTo
                    val requestId = message.data.getInt(KEY_REQUEST_ID)
                    launchRequest(requestId) {
                        val result = performLocalPostModeration(request)
                        sendReply(replyTo, result.toModerationBundle(requestId))
                    }
                    true
                }
                MSG_CANCEL_REQUEST -> {
                    cancelRequest(message.data.getInt(KEY_REQUEST_ID))
                    true
                }
                else -> false
            }
        }
    )

    override fun onCreate() {
        super.onCreate()
        MlKitContext.initializeIfNeeded(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder = incomingMessenger.binder

    override fun onDestroy() {
        requestJobs.values.forEach { it.cancel() }
        requestJobs.clear()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun launchRequest(requestId: Int, block: suspend () -> Unit) {
        requestJobs.remove(requestId)?.cancel()
        val job = serviceScope.launch {
            try {
                block()
            } finally {
                // A duplicate id cancels and replaces the previous job. The
                // previous job must not remove the replacement from the map
                // when its cancellation finally runs.
                requestJobs.remove(requestId, coroutineContext[Job])
            }
        }
        requestJobs[requestId] = job
        if (job.isCompleted) {
            requestJobs.remove(requestId, job)
        }
    }

    private fun cancelRequest(requestId: Int) {
        requestJobs.remove(requestId)?.cancel()
    }

    private fun sendReply(replyTo: Messenger?, bundle: Bundle) {
        if (replyTo == null) return
        val _ = runCatching {
            val reply = Message.obtain()
            reply.data = bundle
            replyTo.send(reply)
        }
    }
}

private suspend fun requestRemoteThreadSummary(
    context: Context,
    input: ThreadSummaryInput,
    owner: Any? = null
): Result<ThreadSummary>? {
    val bundle = Bundle().apply {
        putInt(KEY_REQUEST_ID, aiRequestIds.getAndIncrement())
        putString(KEY_THREAD_ID, input.threadId)
        putString(KEY_THREAD_TITLE, input.title)
        putPosts(
            posts = input.posts.take(AI_IPC_SUMMARY_MAX_POSTS),
            maxMessageChars = AI_IPC_SUMMARY_MAX_MESSAGE_CHARS,
            maxTotalMessageChars = AI_IPC_SUMMARY_MAX_TOTAL_MESSAGE_CHARS
        )
    }
    val response = requestRemoteAi(
        context = context,
        what = MSG_SUMMARIZE_THREAD,
        data = bundle,
        timeoutMillis = AI_REMOTE_REQUEST_TIMEOUT_MILLIS,
        owner = owner
    ) ?: return null

    if (!response.getBoolean(KEY_SUCCESS)) {
        return Result.failure(IllegalStateException(response.getString(KEY_ERROR) ?: "Gemini Nano 要約に失敗しました。"))
    }
    return Result.success(
        normalizeThreadSummary(
            ThreadSummary(
                headline = response.getString(KEY_SUMMARY_HEADLINE).orEmpty(),
                bullets = response.getStringArrayList(KEY_SUMMARY_BULLETS).orEmpty(),
                providerLabel = response.getString(KEY_PROVIDER_LABEL) ?: "Gemini Nano"
            )
        )
    )
}

private suspend fun requestRemoteAvailability(
    context: Context,
    startDownloadIfNeeded: Boolean,
    onProgress: ((AiAvailability) -> Unit)?,
    owner: Any? = null
): AiAvailability? {
    val bundle = Bundle().apply {
        putInt(KEY_REQUEST_ID, aiRequestIds.getAndIncrement())
        putBoolean(KEY_START_DOWNLOAD, startDownloadIfNeeded)
    }
    val response = requestRemoteAi(
        context = context,
        what = MSG_CHECK_AVAILABILITY,
        data = bundle,
        timeoutMillis = if (startDownloadIfNeeded) {
            AI_REMOTE_DOWNLOAD_TIMEOUT_MILLIS
        } else {
            AI_REMOTE_AVAILABILITY_TIMEOUT_MILLIS
        },
        onProgress = { progress ->
            progress.toAiAvailability()?.let { onProgress?.invoke(it) }
        },
        owner = owner
    ) ?: return null
    return response.toAiAvailability()
}
private suspend fun requestRemotePostModeration(
    context: Context,
    input: PostModerationInput,
    owner: Any? = null
): Result<List<PostModerationResult>>? {
    val postChunks = buildPostModerationSourceChunks(input)
    if (postChunks.isEmpty()) {
        return Result.success(emptyList())
    }
    val mergedResults = linkedMapOf<String, PostModerationResult>()
    for (source in postChunks) {
        val chunkResult = requestRemotePostModerationChunk(
            context = context,
            sourceText = source,
            owner = owner
        ) ?: return null
        chunkResult.getOrElse { return Result.failure(it) }
            .forEach { result ->
                mergedResults[result.postId] = result
            }
    }
    return Result.success(mergedResults.values.toList())
}

private suspend fun requestRemotePostModerationChunk(
    context: Context,
    sourceText: String,
    owner: Any? = null
): Result<List<PostModerationResult>>? {
    val bundle = Bundle().apply {
        putInt(KEY_REQUEST_ID, aiRequestIds.getAndIncrement())
        putString(KEY_MODERATION_SOURCE, sourceText)
    }
    val response = requestRemoteAi(
        context = context,
        what = MSG_CLASSIFY_POSTS,
        data = bundle,
        timeoutMillis = AI_REMOTE_REQUEST_TIMEOUT_MILLIS,
        owner = owner
    ) ?: return null

    if (!response.getBoolean(KEY_SUCCESS)) {
        return Result.failure(IllegalStateException(response.getString(KEY_ERROR) ?: "Gemini Nano 荒らし判定に失敗しました。"))
    }

    val ids = response.getStringArrayList(KEY_MODERATION_IDS).orEmpty()
    val hideFlags = response.getBooleanArray(KEY_MODERATION_HIDE) ?: BooleanArray(ids.size)
    val reasons = response.getStringArrayList(KEY_MODERATION_REASONS).orEmpty()
    val confidences = response.getFloatArray(KEY_MODERATION_CONFIDENCES) ?: FloatArray(ids.size)
    return Result.success(
        ids.mapIndexed { index, postId ->
            PostModerationResult(
                postId = postId,
                shouldHide = hideFlags.getOrElse(index) { false },
                reason = reasons.getOrNull(index)?.takeIf { it.isNotBlank() },
                confidence = confidences.getOrElse(index) { 0f }
            )
        }
    )
}

private suspend fun requestRemoteAi(
    context: Context,
    what: Int,
    data: Bundle,
    timeoutMillis: Long,
    onProgress: ((Bundle) -> Unit)? = null,
    owner: Any? = null
): Bundle? {
    return aiRemoteServiceSession.request(
        context = context,
        what = what,
        data = data,
        timeoutMillis = timeoutMillis,
        onProgress = onProgress,
        owner = owner
    )
}

private class AndroidAiRemoteServiceSession {
    private val requestMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    // Context.bindService can synchronously cross into ActivityManager and wait
    // for service/package state.  Keep that call away from the app's UI Looper;
    // ServiceConnection callbacks are marshalled back to the main handler below.
    private val bindScope = CoroutineScope(SupervisorJob() + AppDispatchers.io)
    private var connection: ServiceConnection? = null
    private var remoteMessenger: Messenger? = null
    private val bindWaiters = AiBindWaiters<Messenger>()
    private var activeDisconnectHandler: (() -> Unit)? = null
    private var activeRequestId: Int? = null
    private var activeOwner: Any? = null
    private var activeAbort: (() -> Unit)? = null
    private var idleUnbindRunnable: Runnable? = null

    /**
     * Cancels the active request only when [owner] issued it. The worker sends no
     * reply for a cancelled job, so the waiting caller is resumed here; otherwise
     * it would hold [requestMutex] until its timeout and block every other caller.
     */
    fun cancelActiveRequests(owner: Any?) {
        mainHandler.post {
            if (activeRequestId != null && activeOwner === owner) activeAbort?.invoke()
        }
    }

    suspend fun request(
        context: Context,
        what: Int,
        data: Bundle,
        timeoutMillis: Long,
        onProgress: ((Bundle) -> Unit)?,
        owner: Any? = null,
        queueTimeoutMillis: Long = timeoutMillis
    ): Bundle? = requestMutex.withLockWithin(queueTimeoutMillis) {
        // The deadline starts once this request owns the worker; the wait before it is bounded
        // separately, so a caller without its own deadline (availability) cannot queue forever.
        withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
            suspendCancellableCoroutine { continuation ->
                val appContext = context.applicationContext
                val requestId = data.getInt(KEY_REQUEST_ID)
                val completed = AtomicBoolean(false)

                lateinit var handleDisconnect: () -> Unit
                var waitingForBind: ((Messenger?) -> Unit)? = null

                fun finish(bundle: Bundle?) {
                    if (!completed.compareAndSet(false, true)) return
                    mainHandler.post {
                        // P12-09: an abort (cancelActiveRequests) ends here, not in invokeOnCancellation; a waiter
                        // left behind kept the idle unbind away and the :ai process bound after a slow bind.
                        waitingForBind?.let(bindWaiters::withdraw)
                        if (activeDisconnectHandler === handleDisconnect) {
                            activeDisconnectHandler = null
                        }
                        if (activeRequestId == requestId) {
                            activeRequestId = null
                            activeOwner = null
                            activeAbort = null
                        }
                        scheduleIdleUnbind(appContext)
                    }
                    continuation.resume(bundle)
                }

                val replyMessenger = Messenger(
                    Handler(Looper.getMainLooper()) { message ->
                        if (message.data.getInt(KEY_REQUEST_ID) != requestId) {
                            return@Handler false
                        }
                        if (completed.get()) {
                            return@Handler true
                        }
                        if (!message.data.getBoolean(KEY_RESPONSE_FINAL, true)) {
                            onProgress?.invoke(message.data)
                            return@Handler true
                        }
                        finish(message.data)
                        true
                    }
                )

                fun sendRequest(remote: Messenger) {
                    val request = Message.obtain(null, what).apply {
                        this.data = data
                        replyTo = replyMessenger
                    }
                    try {
                        remote.send(request)
                    } catch (_: RemoteException) {
                        finish(null)
                    }
                }

                handleDisconnect = {
                    finish(null)
                }

                val onBound: (Messenger?) -> Unit = { remote ->
                    if (completed.get()) {
                        // The coroutine was cancelled while Android was binding the service.
                    } else if (remote == null) {
                        finish(null)
                    } else {
                        sendRequest(remote)
                    }
                }
                waitingForBind = onBound

                continuation.invokeOnCancellation {
                    if (completed.compareAndSet(false, true)) {
                        mainHandler.post {
                            // CON-04: stop waiting for the bind, so the idle unbind below can release the :ai process.
                            bindWaiters.withdraw(onBound)
                            sendCancelToWorker(requestId)
                            if (activeRequestId == requestId) {
                                activeRequestId = null
                                activeOwner = null
                                activeAbort = null
                            }
                            if (activeDisconnectHandler === handleDisconnect) {
                                activeDisconnectHandler = null
                            }
                            scheduleIdleUnbind(appContext)
                        }
                    }
                }

                if (completed.get()) {
                    return@suspendCancellableCoroutine
                }

                mainHandler.post {
                    if (completed.get()) {
                        return@post
                    }
                    cancelIdleUnbind()
                    activeDisconnectHandler = handleDisconnect
                    activeRequestId = requestId
                    activeOwner = owner
                    activeAbort = {
                        sendCancelToWorker(requestId)
                        finish(Bundle().apply {
                            putInt(KEY_REQUEST_ID, requestId)
                            putBoolean(KEY_SUCCESS, false)
                            putString(KEY_ERROR, "端末AIの処理を取り消しました。")
                        })
                    }
                    val existingRemote = remoteMessenger
                    if (existingRemote != null) {
                        sendRequest(existingRemote)
                        return@post
                    }
                    bind(appContext, onBound)
                }
            }
        }
    }

    private fun sendCancelToWorker(requestId: Int) {
        val cancel = Message.obtain(null, MSG_CANCEL_REQUEST).apply {
            this.data = Bundle().apply {
                putInt(KEY_REQUEST_ID, requestId)
            }
        }
        val _ = runCatching {
            remoteMessenger?.send(cancel)
        }
    }

    private fun bind(appContext: Context, onReady: (Messenger?) -> Unit) {
        if (!bindWaiters.await(onReady)) return
        val serviceConnection = connection ?: createConnection(appContext).also {
            connection = it
        }
        val intent = Intent(appContext, AndroidAiWorkerService::class.java)
        bindScope.launch {
            val bound = runCatching {
                appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!bound) {
                // CON-04: answers the request waiting now; the one that started the bind may have been replaced.
                // A refused bind still holds the connection until it is unbound (as Android's bindService says).
                mainHandler.post {
                    bindWaiters.bindFailed()
                    unbindNow(appContext, serviceConnection)
                }
            }
        }
    }

    private fun createConnection(appContext: Context): ServiceConnection {
        return object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                // No binder is a null binding, whichever callback brings it.
                if (service == null) return onNullBinding(name)
                remoteMessenger = Messenger(service)
                // A bind nobody waits for any more (its request was cancelled) is released after the idle delay.
                if (!bindWaiters.connected(remoteMessenger) && activeDisconnectHandler == null) {
                    scheduleIdleUnbind(appContext)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                clearRemoteConnection()
                activeDisconnectHandler?.invoke()
            }

            // A binding that died never connects again, and a null binding never connects at all: both are unbound at
            // once, so the next request binds anew. Kept, the next request reused the dead connection and waited out its
            // whole timeout, and the :ai process stayed bound. (A disconnect alone comes back by itself and is kept.)
            override fun onBindingDied(name: ComponentName?) {
                clearRemoteConnection()
                unbindNow(appContext, this)
                activeDisconnectHandler?.invoke()
            }

            override fun onNullBinding(name: ComponentName?) {
                clearRemoteConnection()
                unbindNow(appContext, this)
                activeDisconnectHandler?.invoke()
            }
        }
    }

    /** Unbinds [serviceConnection] now and forgets it, on the main thread, as the idle unbind does. */
    private fun unbindNow(appContext: Context, serviceConnection: ServiceConnection) {
        // A connection never bound throws here; there is nothing to release then.
        val _ = runCatching { appContext.unbindService(serviceConnection) }
        if (connection === serviceConnection) {
            connection = null
            remoteMessenger = null
            bindWaiters.unbound()
        }
    }

    private fun clearRemoteConnection() {
        remoteMessenger = null
        bindWaiters.lost()
    }

    private fun cancelIdleUnbind() {
        idleUnbindRunnable?.let(mainHandler::removeCallbacks)
        idleUnbindRunnable = null
    }

    private fun scheduleIdleUnbind(appContext: Context) {
        cancelIdleUnbind()
        val runnable = Runnable {
            if (activeDisconnectHandler != null || bindWaiters.hasWaiter) return@Runnable
            val serviceConnection = connection ?: return@Runnable
            val _ = runCatching { appContext.unbindService(serviceConnection) }
            if (connection === serviceConnection) {
                connection = null
                remoteMessenger = null
                bindWaiters.unbound()
            }
            idleUnbindRunnable = null
        }
        idleUnbindRunnable = runnable
        mainHandler.postDelayed(runnable, AI_REMOTE_SERVICE_IDLE_UNBIND_MILLIS)
    }
}

private fun Bundle.putPosts(
    posts: List<Post>,
    maxMessageChars: Int = AI_IPC_MAX_MESSAGE_CHARS,
    maxTotalMessageChars: Int = (posts.size.toLong() * maxMessageChars.toLong())
        .coerceIn(0L, Int.MAX_VALUE.toLong())
        .toInt()
) {
    var remainingChars = maxTotalMessageChars.coerceAtLeast(0)
    putStringArrayList(KEY_POST_IDS, ArrayList(posts.map { it.id }))
    putStringArrayList(KEY_POST_SUBJECTS, ArrayList(posts.map { it.subject.orEmpty() }))
    putStringArrayList(
        KEY_POST_MESSAGES,
        ArrayList(
            posts.map { post ->
                val limit = minOf(maxMessageChars, remainingChars)
                val message = postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN).cutText(limit)
                remainingChars = (remainingChars - message.length).coerceAtLeast(0)
                message
            }
        )
    )
}

private fun Bundle.toThreadSummaryInput(): ThreadSummaryInput {
    return ThreadSummaryInput(
        threadId = getString(KEY_THREAD_ID).orEmpty(),
        title = getString(KEY_THREAD_TITLE),
        shown = ShownPosts.received(toPosts())
    )
}

private fun Bundle.toPosts(): List<Post> {
    val ids = getStringArrayList(KEY_POST_IDS).orEmpty()
    val subjects = getStringArrayList(KEY_POST_SUBJECTS).orEmpty()
    val messages = getStringArrayList(KEY_POST_MESSAGES).orEmpty()
    return ids.mapIndexed { index, id ->
        Post(
            id = id,
            order = index + 1,
            author = null,
            subject = subjects.getOrNull(index)?.takeIf { it.isNotBlank() },
            timestamp = "",
            messageHtml = messages.getOrNull(index).orEmpty(),
            imageUrl = null,
            thumbnailUrl = null
        )
    }
}

private fun Result<ThreadSummary>.toSummaryBundle(requestId: Int): Bundle {
    return fold(
        onSuccess = { summary ->
            Bundle().apply {
                putInt(KEY_REQUEST_ID, requestId)
                putBoolean(KEY_SUCCESS, true)
                putString(KEY_SUMMARY_HEADLINE, summary.headline)
                putStringArrayList(KEY_SUMMARY_BULLETS, ArrayList(summary.bullets))
                putString(KEY_PROVIDER_LABEL, summary.providerLabel)
            }
        },
        onFailure = { error ->
            Bundle().apply {
                putInt(KEY_REQUEST_ID, requestId)
                putBoolean(KEY_SUCCESS, false)
                putString(KEY_ERROR, error.message)
            }
        }
    )
}

private fun Result<List<PostModerationResult>>.toModerationBundle(requestId: Int): Bundle {
    return fold(
        onSuccess = { results ->
            Bundle().apply {
                putInt(KEY_REQUEST_ID, requestId)
                putBoolean(KEY_SUCCESS, true)
                putStringArrayList(KEY_MODERATION_IDS, ArrayList(results.map { it.postId }))
                putBooleanArray(KEY_MODERATION_HIDE, results.map { it.shouldHide }.toBooleanArray())
                putStringArrayList(KEY_MODERATION_REASONS, ArrayList(results.map { it.reason.orEmpty() }))
                putFloatArray(KEY_MODERATION_CONFIDENCES, results.map { it.confidence }.toFloatArray())
            }
        },
        onFailure = { error ->
            Bundle().apply {
                putInt(KEY_REQUEST_ID, requestId)
                putBoolean(KEY_SUCCESS, false)
                putString(KEY_ERROR, error.message)
            }
        }
    )
}

private fun AiAvailability.toAvailabilityBundle(requestId: Int, isFinal: Boolean): Bundle {
    return Bundle().apply {
        putInt(KEY_REQUEST_ID, requestId)
        putBoolean(KEY_RESPONSE_FINAL, isFinal)
        putBoolean(KEY_AVAILABILITY_AVAILABLE, isAvailable)
        putString(KEY_AVAILABILITY_REASON, unavailableReason)
        putBoolean(KEY_AVAILABILITY_SUMMARY, supportsThreadSummary)
        putBoolean(KEY_AVAILABILITY_MODERATION, supportsPostModeration)
        putString(KEY_AVAILABILITY_PROVIDER, providerLabel)
        putBoolean(KEY_AVAILABILITY_DOWNLOADING, isDownloadInProgress)
        putBoolean(KEY_AVAILABILITY_DOWNLOADABLE, isModelDownloadable)
        downloadedBytes?.let { putLong(KEY_AVAILABILITY_DOWNLOADED, it) }
        downloadTotalBytes?.let { putLong(KEY_AVAILABILITY_TOTAL, it) }
    }
}

private fun Bundle.toAiAvailability(): AiAvailability? {
    if (!containsKey(KEY_AVAILABILITY_AVAILABLE)) return null
    return AiAvailability(
        isAvailable = getBoolean(KEY_AVAILABILITY_AVAILABLE),
        unavailableReason = getString(KEY_AVAILABILITY_REASON),
        supportsThreadSummary = getBoolean(KEY_AVAILABILITY_SUMMARY),
        supportsPostModeration = getBoolean(KEY_AVAILABILITY_MODERATION),
        providerLabel = getString(KEY_AVAILABILITY_PROVIDER) ?: "Gemini Nano",
        isDownloadInProgress = getBoolean(KEY_AVAILABILITY_DOWNLOADING),
        isModelDownloadable = getBoolean(KEY_AVAILABILITY_DOWNLOADABLE),
        downloadedBytes = if (containsKey(KEY_AVAILABILITY_DOWNLOADED)) {
            getLong(KEY_AVAILABILITY_DOWNLOADED)
        } else {
            null
        },
        downloadTotalBytes = if (containsKey(KEY_AVAILABILITY_TOTAL)) {
            getLong(KEY_AVAILABILITY_TOTAL)
        } else {
            null
        }
    )
}

private suspend fun performAvailabilityCheck(
    appContext: Context,
    startDownloadIfNeeded: Boolean,
    onProgress: ((AiAvailability) -> Unit)?
): AiAvailability {
    val hasAiCore = runCatching {
        @Suppress("DEPRECATION")
        appContext.packageManager.getPackageInfo(AICORE_PACKAGE, 0)
    }.isSuccess

    if (!hasAiCore) {
        return AiAvailability(
            isAvailable = false,
            unavailableReason = "Gemini Nano / AICore がこの端末で確認できません。",
            providerLabel = "Gemini Nano"
        )
    }
    return withContext(AppDispatchers.io) {
        val summarizer = runCatching {
            Summarization.getClient(buildSummarizerOptions(appContext))
        }.getOrElse { error ->
            return@withContext AiAvailability(
                isAvailable = false,
                unavailableReason = error.message ?: "Gemini Nano 要約の可用性を確認できませんでした。",
                providerLabel = "Gemini Nano"
            )
        }
        try {
            resolveGeminiNanoAvailability(
                client = MlKitGeminiNanoModelClient(summarizer),
                startDownload = startDownloadIfNeeded,
                onProgress = onProgress
            )
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            AiAvailability(
                isAvailable = false,
                unavailableReason = error.message ?: "Gemini Nano 要約の可用性を確認できませんでした。",
                providerLabel = "Gemini Nano"
            )
        } finally {
            closeOnAiThreads(summarizer::close)
        }
    }
}

private suspend fun performLocalThreadSummary(
    appContext: Context,
    input: ThreadSummaryInput
): Result<ThreadSummary> = com.valoser.futacha.shared.util.resultCatching {
        val sourceText = buildThreadSummarySourceText(input)
        if (sourceText.isBlank()) {
            return Result.success(buildExtractiveThreadSummary(input, providerLabel = "Gemini Nano"))
        }
        return withContext(AppDispatchers.io) {
            val summarizer = runCatching {
                Summarization.getClient(buildSummarizerOptions(appContext))
            }.getOrElse {
                return@withContext Result.success(buildFallbackThreadSummary(input, providerLabel = "Gemini Nano"))
            }
            try {
                val status = aiCalls.call(AI_STATUS_TIMEOUT_MILLIS) { summarizer.checkFeatureStatus().await() }.getOrNull()
                if (status != FeatureStatus.AVAILABLE) {
                    return@withContext Result.success(buildFallbackThreadSummary(input, providerLabel = "Gemini Nano"))
                }
                val request = SummarizationRequest.builder(sourceText).build()
                // Not in time, refused, or failed: the fallback summary, as a failure was before.
                val result = aiCalls.call(AI_SUMMARY_INFERENCE_TIMEOUT_MILLIS) { summarizer.runInference(request).await() }
                    .getOrNull()
                    ?: return@withContext Result.success(
                        buildFallbackThreadSummary(input, providerLabel = "Gemini Nano")
                    )
                Result.success(
                    parseGeneratedThreadSummary(
                        input = input,
                        generatedText = result.getSummary(),
                        providerLabel = "Gemini Nano",
                        generatedTextHasHeadline = false
                    )
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                Result.success(buildFallbackThreadSummary(input, providerLabel = "Gemini Nano"))
            } finally {
                closeOnAiThreads(summarizer::close)
            }
        }
}

private suspend fun performLocalPostModeration(sourceText: String): Result<List<PostModerationResult>> = com.valoser.futacha.shared.util.resultCatching {
    if (sourceText.isBlank()) return Result.success(emptyList())
    return withContext(AppDispatchers.io) {
        val promptModel = runCatching { Generation.getClient() }.getOrElse { return@withContext Result.failure(it) }
        try {
            check(aiCalls.call(AI_STATUS_TIMEOUT_MILLIS) { promptModel.checkStatus() }.getOrNull() == FeatureStatus.AVAILABLE) {
                "端末AIの準備ができていません。"
            }
            val response = aiCalls.call(AI_POST_MODERATION_TIMEOUT_MILLIS) {
                promptModel.generateContent(localPostModerationInstructions() + "\n" + sourceText)
            }.getOrElse { failure -> if (failure.isNoAnswer()) error("端末AIの判定がタイムアウトしました。") else throw failure }
            Result.success(parsePostModerationBatchResponse(response.candidates.firstOrNull()?.text.orEmpty(), sourceText))
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Result.failure(error)
        } finally { closeOnAiThreads(promptModel::close) }
    }
}

/**
 * Every call to ML Kit and AICore (a service in another process that may answer late or never) goes through here: the
 * caller waits at most its deadline, the call's own work (and a client's close) runs on these threads, and at most
 * [AI_MAX_UNANSWERED] such works stay not ended; past that a call fails at once (GeminiNanoDeadlineArchitectureTest).
 */
private val aiCalls = ServiceCalls("gemini-nano", AI_MAX_UNANSWERED)

/** A download, a status check and a summary or a judgement at once, with room for one that does not end. */
private const val AI_MAX_UNANSWERED = 4

/** Closes a client ([close]) on the AI threads, within the status deadline; the caller does not wait for it. */
private fun closeOnAiThreads(close: () -> Unit) {
    val _ = aiCloses.launch {
        // A close that fails or does not end changes nothing for the caller, who has gone on.
        val _ = aiCalls.call(AI_STATUS_TIMEOUT_MILLIS) { close() }
    }
}

private val aiCloses = CoroutineScope(SupervisorJob() + CoroutineName("gemini-nano-close") + Dispatchers.Default)

private fun Int?.toGeminiNanoFeatureStatus(): GeminiNanoFeatureStatus? = when (this) {
    FeatureStatus.AVAILABLE -> GeminiNanoFeatureStatus.AVAILABLE
    FeatureStatus.DOWNLOADABLE -> GeminiNanoFeatureStatus.DOWNLOADABLE
    FeatureStatus.DOWNLOADING -> GeminiNanoFeatureStatus.DOWNLOADING
    FeatureStatus.UNAVAILABLE -> GeminiNanoFeatureStatus.UNAVAILABLE
    else -> null
}

/** A deadline or a refusal of [aiCalls] ("did not finish in time"), apart from the service's own failure. */
private fun Throwable.isNoAnswer() = this is ServiceNotAnsweredInTimeException || this is ServiceNotAnsweringException

/** ML Kit behind [GeminiNanoModelClient]; runs in the `:ai` worker only. */
private class MlKitGeminiNanoModelClient(private val summarizer: Summarizer) : GeminiNanoModelClient {
    override suspend fun summaryStatus() =
        aiCalls.call(AI_STATUS_TIMEOUT_MILLIS) { summarizer.checkFeatureStatus().await() }.getOrNull().toGeminiNanoFeatureStatus()

    override suspend fun downloadSummary(onEvent: (GeminiNanoDownloadEvent) -> Unit): Boolean {
        val callback = object : DownloadCallback {
            override fun onDownloadStarted(bytesToDownload: Long) = onEvent(GeminiNanoDownloadEvent.Started(bytesToDownload))
            override fun onDownloadProgress(totalBytesDownloaded: Long) = onEvent(GeminiNanoDownloadEvent.Progress(totalBytesDownloaded))
            override fun onDownloadCompleted() = onEvent(GeminiNanoDownloadEvent.Completed)
            override fun onDownloadFailed(error: GenAiException) = onEvent(GeminiNanoDownloadEvent.Failed(error.message))
        }
        // The future's value is a Void (null): a finished download is a success, not a value (the null was read as
        // "not finished in time" whatever happened).
        return aiCalls.call(AI_REMOTE_DOWNLOAD_TIMEOUT_MILLIS) { summarizer.downloadFeature(callback).await() }
            .fold({ true }, { failure -> if (failure.isNoAnswer()) false else throw failure })
    }

    override suspend fun promptStatus(): GeminiNanoFeatureStatus? = aiCalls.call(AI_STATUS_TIMEOUT_MILLIS) {
        val promptModel = Generation.getClient()
        try {
            promptModel.checkStatus()
        } finally {
            promptModel.close()
        }
    }.getOrNull().toGeminiNanoFeatureStatus()

    override suspend fun downloadPrompt(onEvent: (GeminiNanoDownloadEvent) -> Unit) {
        aiCalls.call(AI_REMOTE_DOWNLOAD_TIMEOUT_MILLIS) {
            val promptModel = Generation.getClient()
            try {
                promptModel.download().collect { status ->
                    when (status) {
                        is DownloadStatus.DownloadStarted -> onEvent(GeminiNanoDownloadEvent.Started(status.bytesToDownload))
                        is DownloadStatus.DownloadProgress -> onEvent(GeminiNanoDownloadEvent.Progress(status.totalBytesDownloaded))
                        DownloadStatus.DownloadCompleted -> onEvent(GeminiNanoDownloadEvent.Completed)
                        is DownloadStatus.DownloadFailed -> onEvent(GeminiNanoDownloadEvent.Failed(status.e.message))
                    }
                }
            } finally {
                promptModel.close()
            }
        }.onFailure { failure ->
            // Not finished in time: the status read next tells where it stands. The service's own failure goes on, as
            // before.
            if (!failure.isNoAnswer()) throw failure
        }
    }
}

private fun buildSummarizerOptions(context: Context): SummarizerOptions {
    return SummarizerOptions.builder(context)
        .setInputType(SummarizerOptions.InputType.CONVERSATION)
        .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
        .setLanguage(SummarizerOptions.Language.JAPANESE)
        .build()
}
