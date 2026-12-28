package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.POST_HIDDEN_TEXT_CLASS
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.classic.CLASSIC_URL_BODY_CHAR_CLASS
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.isSiteNoticeLine
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext
import com.valoser.futacha.shared.parser.messageHtmlToLines
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusStore
import kotlin.time.Clock
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.*
import com.valoser.futacha.shared.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map

private const val READ_ALOUD_CANCELLATION_CHECK_INTERVAL = 32

internal data class ReadAloudSegment(
    val postIndex: Int,
    val postId: String,
    val body: String
)

internal sealed interface ReadAloudStatus {
    data object Idle : ReadAloudStatus
    data class Speaking(val segment: ReadAloudSegment) : ReadAloudStatus
    data class Paused(val segment: ReadAloudSegment) : ReadAloudStatus
}

// ASCII URL characters only, so the Japanese text after "https://x/y.jpg　これ" is still read.
private val READ_ALOUD_URL_REGEX = Regex(
    "(?iu)(?<![A-Za-z0-9_])(?:https?|ftp)://$CLASSIC_URL_BODY_CHAR_CLASS+|(?<![A-Za-z0-9_])ttps?://$CLASSIC_URL_BODY_CHAR_CLASS+|(?<![A-Za-z0-9_])ttp://$CLASSIC_URL_BODY_CHAR_CLASS+"
)
private val READ_ALOUD_WHITESPACE_REGEX = Regex("[${REGEX_SPACE}]{2,}")

internal suspend fun buildReadAloudSegments(
    posts: List<Post>,
    textCache: ThreadPostTextCache? = null,
    /** Posts collapsed by the AI filter; they are skipped unless the user revealed them. */
    skippedPostIds: Set<String> = emptySet(),
    /**
     * may 1449267646: read the quoted lines too, each marked so the speaker can read it in a voice of its own
     * ([QuoteVoiceSpeaker]). False skips them as before.
     */
    includeQuotes: Boolean = false
): List<ReadAloudSegment> {
    val segments = ArrayList<ReadAloudSegment>()
    posts.forEachIndexed { index, post ->
        if (index % READ_ALOUD_CANCELLATION_CHECK_INTERVAL == 0) {
            coroutineContext.ensureActive()
            yield()
        }
        if (post.isDeleted || post.id in skippedPostIds) return@forEachIndexed
        val lines = (if (post.messageHtml.contains(POST_HIDDEN_TEXT_CLASS)) messageHtmlToLines(postBodyHtmlFor(post.messageHtml, PostTextUse.SPOKEN)) else textCache?.get(post)?.lines ?: messageHtmlToLines(postBodyHtmlFor(post.messageHtml, PostTextUse.SPOKEN)))
            .map { stripUrlsForReadAloud(it).trim() }
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val quoted = line.startsWith(">") || line.startsWith("＞")
                when {
                    !quoted -> line
                    includeQuotes -> com.valoser.futacha.shared.ui.futaber.futaberQuoteLineToSpeak(line)
                        .takeIf { it.isNotEmpty() }?.let { com.valoser.futacha.shared.ui.futaber.FUTABER_QUOTE_MARK + it }
                    else -> null
                }
            }
        if (containsDeletionNotice(lines)) return@forEachIndexed
        // An isolated post is read without the site's sentence on it.
        val said = lines.filterNot(::isSiteNoticeLine)
        if (said.isEmpty()) return@forEachIndexed
        val body = said.joinToString("\n")
        segments += ReadAloudSegment(index, post.id, body)
    }
    return segments
}

internal fun stripUrlsForReadAloud(value: String): String {
    val withoutUrls = READ_ALOUD_URL_REGEX.replace(value, "")
    return withoutUrls.replace(READ_ALOUD_WHITESPACE_REGEX, " ")
}

internal fun containsDeletionNotice(lines: List<String>): Boolean {
    if (lines.isEmpty()) return false
    return lines.any { line ->
        com.valoser.futacha.shared.model.siteRemovalNotices.any { phrase ->
            line.contains(phrase)
        }
    }
}

internal fun normalizeReadAloudCurrentIndex(
    currentIndex: Int,
    segmentCount: Int
): Int {
    return currentIndex.coerceIn(0, segmentCount.coerceAtLeast(0))
}

internal fun findFirstVisibleReadAloudSegmentIndex(
    segments: List<ReadAloudSegment>,
    firstVisibleItemIndex: Int
): Int {
    if (segments.isEmpty()) return -1
    var left = 0
    var right = segments.lastIndex
    var result = -1
    while (left <= right) {
        val mid = left + (right - left) / 2
        val postIndex = segments[mid].postIndex
        if (postIndex >= firstVisibleItemIndex) {
            result = mid
            right = mid - 1
        } else {
            left = mid + 1
        }
    }
    return result
}

/** ふたちゃ: read the quoted lines too (may 1449267646). Off by default: quotes are skipped as before. */
internal const val FUTACHA_SPEECH_READ_QUOTES_KEY = "compat.futacha.speech.readQuotes"
/** ふたちゃ: the quoted lines in a lower voice (on unless "OFF"); only while [FUTACHA_SPEECH_READ_QUOTES_KEY] is on. */
internal const val FUTACHA_SPEECH_QUOTE_LOW_VOICE_KEY = "compat.futacha.speech.quoteLowVoice"

internal fun futachaReadsQuotes(preferences: Map<String, String>): Boolean = preferences[FUTACHA_SPEECH_READ_QUOTES_KEY] == "ON"
internal fun futachaQuoteLowVoice(preferences: Map<String, String>): Boolean = preferences[FUTACHA_SPEECH_QUOTE_LOW_VOICE_KEY] != "OFF"

/** The lower voice of the quoted lines: the OS voice's pitch 0.5 (as ふたばー風), ずんだもん's lowest pitch. */
internal fun quoteVoiceSettings(base: com.valoser.futacha.shared.audio.SpeechSettings): com.valoser.futacha.shared.audio.SpeechSettings =
    base.copy(pitch = 0.5f, voicevoxPitch = -0.15f)

/**
 * Speaks bodies whose quoted lines are spoken apart, in a voice of their own. Every run of a body, and those of the posts
 * after it, are told ahead with the voice each is spoken in: told only by its first run and in the voice set at the
 * moment, what was made ahead was used up by the body's own runs or was in the wrong pitch, and the voice waited.
 */
internal class QuoteVoiceSpeaker(
    private val speaker: com.valoser.futacha.shared.audio.TextSpeaker,
    private val base: () -> com.valoser.futacha.shared.audio.SpeechSettings,
    /** The voice of the quoted lines from the base one; the same one reads them like the rest. */
    private val quote: (com.valoser.futacha.shared.audio.SpeechSettings) -> com.valoser.futacha.shared.audio.SpeechSettings
) {
    @Volatile private var following: List<com.valoser.futacha.shared.audio.UpcomingSpeech> = emptyList()
    @Volatile private var rest: List<com.valoser.futacha.shared.audio.UpcomingSpeech> = emptyList()

    private fun runsOf(text: String): List<com.valoser.futacha.shared.audio.UpcomingSpeech> {
        val settings = base()
        // A body without quote marks is one call.
        if (!text.contains(com.valoser.futacha.shared.ui.futaber.FUTABER_QUOTE_MARK))
            return listOf(com.valoser.futacha.shared.audio.UpcomingSpeech(text, settings))
        return com.valoser.futacha.shared.ui.futaber.futaberSpeechRuns(text).map { run ->
            com.valoser.futacha.shared.audio.UpcomingSpeech(run.text, if (run.quoted) quote(settings) else settings)
        }
    }

    private fun tell() = speaker.hintNext(rest + following)

    /** The bodies after the one spoken now, in order. */
    fun hintNext(texts: List<String>) { following = texts.flatMap(::runsOf); tell() }

    suspend fun speak(text: String) {
        val runs = runsOf(text)
        try {
            runs.forEachIndexed { index, run ->
                rest = runs.subList(index + 1, runs.size)
                tell()
                speaker.configure(run.settings)
                speaker.speak(run.text)
            }
        } finally {
            rest = emptyList()
            // Also when the reading is paused or stopped in a quoted run (from the notification, in the background): the
            // lower voice stayed for every body after it, with no recomposition there to put the base one back.
            speaker.configure(base())
        }
    }
}

@Composable
internal fun ThreadReadAloudWatchEffects(
    boardId: String, effectiveBoardUrl: String, threadId: String,
    readAloudSegments: List<ReadAloudSegment>,
    currentStatus: () -> ReadAloudStatus,
    currentIndex: () -> Int,
    setIndex: (Int) -> Unit
) {
    ThreadReadAloudIndexEffect(
        segments = readAloudSegments,
        currentStatus = currentStatus,
        currentIndex = currentIndex,
        onCurrentReadAloudIndexChanged = setIndex
    )
    val latestSegments by rememberUpdatedState(readAloudSegments)
    val latestStatus by rememberUpdatedState(currentStatus)
    val latestIndex by rememberUpdatedState(currentIndex)
    DisposableEffect(boardId, effectiveBoardUrl, threadId) {
        onDispose { WatchReadAloudStatusStore.clearIfMatches(boardId, effectiveBoardUrl, threadId) }
    }
    // Observe session state without waiting for a UI frame: recomposition is paused with the screen off.
    LaunchedEffect(boardId, effectiveBoardUrl, threadId) {
        snapshotFlow {
            val state = when (latestStatus()) {
                is ReadAloudStatus.Speaking -> WatchReadAloudPlaybackState.Speaking
                is ReadAloudStatus.Paused -> WatchReadAloudPlaybackState.Paused
                ReadAloudStatus.Idle -> null
            }
            Triple(state, resolveWatchReadAloudProgressUpdateBucket(state, latestIndex(), latestSegments.size), latestSegments.size)
        }.collect { (state, _, count) ->
            if (state == null) {
                WatchReadAloudStatusStore.clearIfMatches(boardId, effectiveBoardUrl, threadId)
            } else {
                val segment = when (val status = latestStatus()) {
                    is ReadAloudStatus.Speaking -> status.segment
                    is ReadAloudStatus.Paused -> status.segment
                    ReadAloudStatus.Idle -> null
                }
                WatchReadAloudStatusStore.update(WatchReadAloudStatus(
                    boardId = boardId, boardUrl = effectiveBoardUrl, threadId = threadId,
                    state = state, postId = segment?.postId,
                    currentIndex = latestIndex().coerceAtLeast(0), totalPosts = count,
                    updatedAtMillis = Clock.System.now().toEpochMilliseconds()
                ))
            }
        }
    }
}

private fun resolveWatchReadAloudProgressUpdateBucket(
    playbackState: WatchReadAloudPlaybackState?,
    currentIndex: Int,
    totalPosts: Int
): Int {
    if (playbackState == null) return -1
    val normalizedIndex = currentIndex.coerceAtLeast(0)
    val lastIndex = totalPosts - 1
    return when {
        playbackState == WatchReadAloudPlaybackState.Paused -> normalizedIndex
        normalizedIndex == 0 -> 0
        lastIndex >= 0 && normalizedIndex >= lastIndex -> lastIndex
        else -> normalizedIndex / WATCH_READ_ALOUD_PROGRESS_UPDATE_STEP
    }
}
