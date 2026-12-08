package com.valoser.futacha.shared.media.source

import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.FutachaHttpAttributeKey
import com.valoser.futacha.shared.network.http.attributeOrNull
import com.valoser.futacha.shared.network.http.putAttribute

private val OriginalMediaSourceAttribute = FutachaHttpAttributeKey<OriginalMediaSource>("FutachaOriginalMediaSource")

/**
 * Bind once while constructing the host graph, before publishing the screens' port (10-7c: on the port, by identity,
 * in place of the Ktor client's attribute). Save services and background jobs resolve the same app-owned source as
 * Coil. This binding does not own/close the source and never decorates it with prompt parsing.
 */
fun FutachaHttp.bindOriginalMediaSource(source: OriginalMediaSource) {
    val previous = attributeOrNull(OriginalMediaSourceAttribute)
    check(previous == null || previous === source) { "Original media source is already bound" }
    putAttribute(OriginalMediaSourceAttribute, source)
}

internal fun FutachaHttp.originalMediaSourceOrNull(): OriginalMediaSource? =
    attributeOrNull(OriginalMediaSourceAttribute)
