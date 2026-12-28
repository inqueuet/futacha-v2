@file:MustUseReturnValues

package com.valoser.futacha.shared.network.aimoge

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.time.Instant

/** What became of one held time the person was interested in: [threadUrl] when it was held, else [reason] why not. */
internal data class AimogeEventResult(
    val eventId: String, val slug: String, val startsAt: Instant?, val judgedAt: Instant, val threadUrl: String?, val reason: String?
)

private val resultSlugShape = Regex("[a-z0-9](?:[a-z0-9-]{0,30}[a-z0-9])?")
private val resultThreadShape = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

/** Null for a row without its event, its board or the time it was judged. */
internal fun aimogeEventResultOf(row: JsonObject): AimogeEventResult? {
    fun text(name: String): String? = (row[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    fun time(name: String): Instant? = text(name)?.let { runCatching { Instant.parse(it) }.getOrNull() }
    val slug = text("slug")?.takeIf(resultSlugShape::matches) ?: return null
    return AimogeEventResult(
        eventId = text("eventId") ?: return null, slug = slug, startsAt = time("startsAt"), judgedAt = time("judgedAt") ?: return null,
        threadUrl = text("threadId")?.takeIf(resultThreadShape::matches)?.let { "https://nijiurachan.net/b/$slug/thread/$it" }, reason = text("reason")
    )
}
