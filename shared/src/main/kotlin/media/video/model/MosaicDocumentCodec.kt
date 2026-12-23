@file:MustUseReturnValues

package com.valoser.futacha.shared.media.video.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.nio.ByteBuffer
import kotlin.io.encoding.Base64

/**
 * A [MosaicDocument] as text, for a video edit kept across the process ending (VideoEditSession). Read back only whole
 * and valid (the document's and the regions' own checks run as it is made): anything else is null, and the edit starts
 * from a blank document rather than from part of one. A trajectory is packed (time, box, uncertain flag per sample) and
 * a mask is its bits, both in Base64. Versioned, so a later form can read this one.
 */
internal object MosaicDocumentCodec {
    private const val VERSION = 1
    private const val SAMPLE_BYTES = 8 + 4 * 4 + 1

    fun encode(document: MosaicDocument): String = buildJsonObject {
        put("v", VERSION)
        put("regions", buildJsonArray {
            document.regions.forEach { r ->
                add(buildJsonObject {
                    put("id", r.id)
                    put("shape", r.shape.name)
                    put("start", r.startUs)
                    put("end", r.endUs)
                    put("block", r.blockFraction)
                    put("interpolate", r.interpolate)
                    put("keyframes", buildJsonArray {
                        r.keyframes.forEach { k ->
                            add(buildJsonArray { add(JsonPrimitive(k.timeUs)); bounds(k.bounds).forEach { add(JsonPrimitive(it)) } })
                        }
                    })
                    put("trajectory", r.trajectory?.let { JsonPrimitive(Base64.encode(pack(it))) } ?: JsonNull)
                    put("label", r.label?.let(::JsonPrimitive) ?: JsonNull)
                    put("darkness", r.darkness)
                    put("style", r.style.name)
                    put("masks", buildJsonArray {
                        r.masks.forEach { m ->
                            add(buildJsonArray { add(JsonPrimitive(m.timeUs)); add(m.mask?.let { JsonPrimitive(Base64.encode(it.toBytes())) } ?: JsonNull) })
                        }
                    })
                    put("margin", r.maskMargin)
                })
            }
        })
        put("review", document.review?.let { review ->
            buildJsonObject {
                put("start", review.startUs)
                put("end", review.endUs)
                put("frames", review.frameCount)
                put("description", review.description)
                put("issues", buildJsonArray {
                    review.issues.forEach { issue ->
                        add(buildJsonObject { put("time", issue.timeUs); put("end", issue.endUs); put("reason", issue.reason) })
                    }
                })
                put("confirmed", review.confirmed)
            }
        } ?: JsonNull)
    }.toString()

    /**
     * The document [text] holds, whole and valid. A text that is not one is a failure, never "no document": an edit
     * opened empty in its place shows a picture without the masks the person drew, and the next edit writes over the text.
     */
    @Suppress("TooGenericExceptionCaught") // whatever a damaged text makes fail, answered
    fun decode(text: String): Result<MosaicDocument> = try {
        val root = Json.parseToJsonElement(text).jsonObject
        if (root.getValue("v").jsonPrimitive.intOrNull != VERSION) Result.failure(IllegalStateException("Written by another version"))
        else Result.success(MosaicDocument(
            regions = root.getValue("regions").jsonArray.map { element ->
                val r = element.jsonObject
                MosaicRegion(
                    id = r.getValue("id").jsonPrimitive.content,
                    shape = MosaicShape.valueOf(r.getValue("shape").jsonPrimitive.content),
                    startUs = r.long("start"),
                    endUs = r.long("end"),
                    blockFraction = r.float("block"),
                    interpolate = r.bool("interpolate"),
                    keyframes = r.getValue("keyframes").jsonArray.map { k ->
                        val parts = k.jsonArray
                        require(parts.size == 5)
                        MosaicKeyframe(parts[0].jsonPrimitive.longOrNull ?: error("time"), boundsOf(parts.drop(1).map { it.jsonPrimitive.floatOrNull ?: error("bounds") }))
                    },
                    trajectory = (r["trajectory"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.let { unpack(Base64.decode(it)) },
                    label = (r["label"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content,
                    darkness = r.float("darkness"),
                    style = MosaicStyle.valueOf(r.getValue("style").jsonPrimitive.content),
                    masks = r.getValue("masks").jsonArray.map { m ->
                        val parts = m.jsonArray
                        require(parts.size == 2)
                        val bits = (parts[1] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
                        MosaicMaskKeyframe(parts[0].jsonPrimitive.longOrNull ?: error("time"), bits?.let { MosaicMask.fromBytes(Base64.decode(it)) ?: error("mask") })
                    },
                    maskMargin = r.getValue("margin").jsonPrimitive.intOrNull ?: error("margin"),
                )
            },
            review = (root["review"] as? JsonObject)?.let { review ->
                MosaicReview(
                    startUs = review.long("start"),
                    endUs = review.long("end"),
                    frameCount = review.getValue("frames").jsonPrimitive.intOrNull ?: error("frames"),
                    description = review.getValue("description").jsonPrimitive.content,
                    issues = review.getValue("issues").jsonArray.map { issue ->
                        val i = issue.jsonObject
                        MosaicAnalysisIssue(i.long("time"), i.long("end"), i.getValue("reason").jsonPrimitive.content)
                    },
                    confirmed = review.bool("confirmed"),
                )
            },
        ))
    } catch (failure: kotlinx.coroutines.CancellationException) {
        throw failure
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    private fun bounds(b: MosaicBounds) = listOf(b.centerX, b.centerY, b.width, b.height)
    private fun boundsOf(values: List<Float>): MosaicBounds {
        require(values.size == 4 && values.all { it.isFinite() })
        return MosaicBounds(values[0], values[1], values[2], values[3])
    }

    private fun pack(trajectory: MosaicTrajectory): ByteArray {
        val buffer = ByteBuffer.allocate(trajectory.size * SAMPLE_BYTES)
        for (i in 0 until trajectory.size) {
            buffer.putLong(trajectory.timeAt(i))
            bounds(trajectory.boundsAtIndex(i)).forEach(buffer::putFloat)
            buffer.put(if (trajectory.uncertainAt(i)) 1 else 0)
        }
        return buffer.array()
    }

    private fun unpack(bytes: ByteArray): MosaicTrajectory {
        require(bytes.isNotEmpty() && bytes.size % SAMPLE_BYTES == 0)
        val buffer = ByteBuffer.wrap(bytes)
        val builder = MosaicTrajectory.Builder()
        repeat(bytes.size / SAMPLE_BYTES) {
            val time = buffer.long
            val box = boundsOf(List(4) { buffer.float })
            builder.add(time, box, uncertain = buffer.get() == 1.toByte())
        }
        return builder.build()
    }

    private fun JsonObject.long(key: String): Long = getValue(key).jsonPrimitive.longOrNull ?: error(key)
    private fun JsonObject.float(key: String): Float = getValue(key).jsonPrimitive.floatOrNull?.takeIf { it.isFinite() } ?: error(key)
    private fun JsonObject.bool(key: String): Boolean = getValue(key).jsonPrimitive.booleanOrNull ?: error(key)
}
