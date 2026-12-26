package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.withSilenceLimit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * How long an archive may stay silent before the next one is asked. Silence only: a page that is arriving, or that this
 * phone is parsing, is waited for ([withSilenceLimit]). The shares of a fixed time given out before (1.9 s, or 4 s
 * for all of them together) took in the parsing, so on a slow phone every thread of some 600 replies or more was
 * reported as in no archive.
 */
internal const val ARCHIVE_SILENCE_LIMIT_MILLIS = 5_000L

/**
 * The same where the archives only fill gaps of a page already in hand: that page waits for them, so a silent archive
 * holds it up for less.
 */
internal const val ARCHIVE_SUPPLEMENT_SILENCE_LIMIT_MILLIS = 2_000L

/** What one archive answered: its copy of the thread, or why there is none. */
internal class ArchiveAnswer(val url: String, val content: Result<ThreadPageContent>)

/**
 * Asks the archives of [candidates] for thread [threadId], one after another, and stops at the first whose copy, put
 * together with the copies before it, is [enough]. The one way the archives are asked for a thread, in every mode.
 *
 * One at a time: asked all at once, a slow phone took half as long again for a long thread, parsing copies it did not
 * need. A copy of another thread is a failure, never merged in. Only a cancel of the caller is thrown.
 */
internal suspend fun askArchivesInTurn(
    candidates: List<String>,
    threadId: String,
    silenceLimitMillis: Long,
    enough: suspend (ThreadPage) -> Boolean,
    load: suspend (String) -> ThreadPageContent,
): List<ArchiveAnswer> {
    val answers = mutableListOf<ArchiveAnswer>()
    for (url in candidates) {
        val content = try {
            val page = withSilenceLimit(silenceLimitMillis) { load(url) }
            require(page.page.posts.isNotEmpty() && page.page.threadId == threadId) { "対象スレッドの本文を取得できませんでした" }
            Result.success(page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // told as the archive's answer
            Result.failure(failure)
        }
        answers += ArchiveAnswer(url, content)
        if (content.isSuccess && enough(checkNotNull(mergedArchiveCopy(answers)))) break
    }
    return answers
}

/** The copies of [answers] put together, the first archive's posts winning; null when none has the thread. */
internal suspend fun mergedArchiveCopy(answers: List<ArchiveAnswer>): ThreadPage? {
    val pages = answers.mapNotNull { it.content.getOrNull()?.page }
    val first = pages.firstOrNull() ?: return null
    if (pages.size == 1) return first
    return withContext(AppDispatchers.parsing) { mergeCompatThreadPages(first, pages.drop(1)) }
}
