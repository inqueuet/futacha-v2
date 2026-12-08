package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.model.Post
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable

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

data class ThreadSummaryInput(
    val threadId: String,
    val title: String?,
    val posts: List<Post>,
    val sourceKey: String = threadId,
    val isTruncated: Boolean = false
)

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

