package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.util.replaceHtmlBreakTags
import com.valoser.futacha.shared.util.stripHtmlTagsLinear

/** How long a mode waits for a summary by an external service (a long thread is asked for in parts). */
internal const val EXTERNAL_THREAD_SUMMARY_TIMEOUT_MS = 300_000L

private const val SUMMARY_MAX_SOURCE_POSTS = 80
private const val SUMMARY_MAX_SOURCE_CHARS = 10_000
private const val SUMMARY_MAX_POST_SOURCE_CHARS = 12_000
private const val SUMMARY_MAX_BULLETS = 4
private const val SUMMARY_MAX_HEADLINE_CHARS = 120
private const val SUMMARY_MAX_BULLET_CHARS = 300
private const val SUMMARY_MAX_OUTPUT_CHARS = 1_000

private val whitespaceRegex = Regex("[${REGEX_SPACE}]+")
private val quoteLineRegex = Regex("^>+")
private val summaryLineMarkerRegex = Regex("""^(\p{Nd}+[.)、][${REGEX_SPACE}]*|[-・*•●][${REGEX_SPACE}]*)""")
private val urlRegex = Regex("""https?://[^${REGEX_SPACE}]+|www\.[^${REGEX_SPACE}]+""", RegexOption.IGNORE_CASE)

fun buildExtractiveThreadSummary(
    input: ThreadSummaryInput,
    providerLabel: String
): ThreadSummary {
    val lines = input.posts
        .asSequence()
        .take(SUMMARY_MAX_SOURCE_POSTS)
        .flatMap { post -> post.toSummaryLines().asSequence() }
        .map { it.trim() }
        .filter { it.length >= 8 && !quoteLineRegex.containsMatchIn(it) }
        .distinctBy { it.lowercase() }
        .take(SUMMARY_MAX_BULLETS)
        .toList()

    val headline = input.title
        ?.takeIf { it.isNotBlank() }
        ?: lines.firstOrNull()
        ?: "このスレの要約"

    val bullets = if (lines.isNotEmpty()) {
        lines
    } else {
        listOf("本文が短いため、要約できる内容がまだありません。")
    }

    return buildLimitedThreadSummary(
        headline = headline,
        bullets = bullets,
        providerLabel = providerLabel
    )
}

fun buildThreadSummarySourceText(input: ThreadSummaryInput): String {
    val lines = input.posts
        .asSequence()
        .take(SUMMARY_MAX_SOURCE_POSTS)
        .flatMap { post -> post.toSummaryBodyLines().asSequence() }
        .map { it.trim() }
        .filter { it.length >= 4 }
        .distinctBy { it.lowercase() }
    return buildString(SUMMARY_MAX_SOURCE_CHARS) {
        val iterator = lines.iterator()
        while (iterator.hasNext() && length < SUMMARY_MAX_SOURCE_CHARS) {
            val line = iterator.next()
            if (isNotEmpty()) append('\n')
            append(line.cutText(SUMMARY_MAX_SOURCE_CHARS - length))
        }
    }.trim()
}

fun parseGeneratedThreadSummary(
    input: ThreadSummaryInput,
    generatedText: String,
    providerLabel: String,
    generatedTextHasHeadline: Boolean
): ThreadSummary {
    val lines = generatedText
        .cutText(SUMMARY_MAX_SOURCE_CHARS)
        .lines()
        .map { it.trim().replace(summaryLineMarkerRegex, "").trim() }
        .filter { it.isNotBlank() }
        .distinctBy { it.lowercase() }

    if (lines.isEmpty()) {
        return buildExtractiveThreadSummary(input, providerLabel = providerLabel)
    }

    val generatedHeadline = lines.firstOrNull()
    val fallbackHeadline = input.title?.takeIf { it.isNotBlank() }
        ?: "このスレの要約"
    val headline = if (generatedTextHasHeadline) {
        generatedHeadline ?: fallbackHeadline
    } else {
        fallbackHeadline
    }
    val bullets = if (generatedTextHasHeadline) {
        lines.drop(1)
    } else {
        lines
    }
        .take(SUMMARY_MAX_BULLETS)
        .ifEmpty { buildExtractiveThreadSummary(input, providerLabel = providerLabel).bullets }

    return buildLimitedThreadSummary(
        headline = headline,
        bullets = bullets,
        providerLabel = providerLabel
    )
}

fun normalizeThreadSummary(summary: ThreadSummary): ThreadSummary {
    return buildLimitedThreadSummary(
        headline = summary.headline,
        bullets = summary.bullets,
        providerLabel = summary.providerLabel
    )
}

private fun buildLimitedThreadSummary(
    headline: String,
    bullets: List<String>,
    providerLabel: String
): ThreadSummary {
    val limitedHeadline = headline
        .limitSummaryText(SUMMARY_MAX_HEADLINE_CHARS)
        .ifBlank { "このスレの要約" }
    var remainingChars = (SUMMARY_MAX_OUTPUT_CHARS - limitedHeadline.length).coerceAtLeast(0)
    val limitedBullets = bullets
        .mapNotNull { bullet ->
            if (remainingChars <= 0) return@mapNotNull null
            val normalized = bullet.replace(whitespaceRegex, " ").trim()
            if (normalized.isBlank()) return@mapNotNull null
            val limit = minOf(SUMMARY_MAX_BULLET_CHARS, remainingChars)
            val limited = normalized.limitSummaryText(limit)
            remainingChars = (remainingChars - limited.length).coerceAtLeast(0)
            limited
        }
        .ifEmpty { listOf("本文が短いため、要約できる内容がまだありません。") }

    return ThreadSummary(
        headline = limitedHeadline,
        bullets = limitedBullets,
        providerLabel = providerLabel
    )
}

private fun Post.toSummaryLines(): List<String> {
    return toSummaryBodyLines()
        .filter { !quoteLineRegex.containsMatchIn(it) }
}

private fun Post.toSummaryBodyLines(): List<String> {
    return stripHtmlTagsLinear(
        replaceHtmlBreakTags(
            postBodyHtmlFor(messageHtml, PostTextUse.LEAVES_THE_SCREEN).cutText(SUMMARY_MAX_POST_SOURCE_CHARS),
            lineBreakReplacement = "\n",
            paragraphReplacement = "\n"
        )
    )
        .decodeBasicHtmlEntities()
        .split('\n')
        .map { line ->
            line
                .replace(urlRegex, " ")
                .replace(whitespaceRegex, " ")
                .trim()
        }
        .filter { it.isNotBlank() }
}

private fun String.limitSummaryText(maxChars: Int): String {
    val normalized = replace(whitespaceRegex, " ").trim()
    if (maxChars <= 0) return ""
    return if (normalized.length <= maxChars) {
        normalized
    } else if (maxChars == 1) {
        "…"
    } else {
        normalized.cutText(maxChars - 1).trimEnd() + "…"
    }
}

/**
 * The references decoded once, left to right, by the shared decoder (as the thread is shown): "&amp;gt;" is the text
 * "&gt;", never a quote, "&#X3E;" is a quote as "&#x3e;" is, and only Unicode scalar values are made (a reference to a
 * surrogate stays as written). Before, replace after replace decoded twice, read only a lowercase x, and made a lone
 * surrogate from "&#xD800;".
 */
internal fun String.decodeBasicHtmlEntities(): String = com.valoser.futacha.shared.parser.HtmlEntityDecoder.decode(this)

