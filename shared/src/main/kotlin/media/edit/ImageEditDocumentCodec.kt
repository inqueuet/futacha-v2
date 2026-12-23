@file:MustUseReturnValues

package com.valoser.futacha.shared.media.edit

import com.valoser.futacha.shared.media.video.model.MosaicMask
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64

/**
 * An [ImageEditDocument] as text, for an editing session kept in a private file (EditSessionFiles). Read back only whole
 * and valid ([ImageEditDocument.validated]): anything else is a failure, and the session is not opened from part of one. Versioned, so a later form can read this one.
 */
internal object ImageEditDocumentCodec {
    private const val VERSION = 1

    fun encode(document: ImageEditDocument): String = buildJsonObject {
        put("v", VERSION)
        put("strokes", buildJsonArray {
            document.strokes.forEach { stroke ->
                add(buildJsonObject {
                    put("d", stroke.diameter)
                    put("e", stroke.erase)
                    put("p", buildJsonArray { stroke.points.forEach { add(JsonPrimitive(it.x)); add(JsonPrimitive(it.y)) } })
                })
            }
        })
        put("regions", buildJsonArray {
            document.regions.forEach { r ->
                add(buildJsonObject {
                    put("id", r.id)
                    put("b", buildJsonArray { listOf(r.bounds.left, r.bounds.top, r.bounds.width, r.bounds.height).forEach { add(JsonPrimitive(it)) } })
                    put("s", r.style.name)
                    put("bf", r.blockFraction)
                    put("dk", r.darkness)
                    put("lb", r.label?.let(::JsonPrimitive) ?: JsonNull)
                    put("cf", r.confidence?.let(::JsonPrimitive) ?: JsonNull)
                    put("c", r.contour?.let { JsonPrimitive(Base64.encode(it.toBytes())) } ?: JsonNull)
                    put("cm", r.contourMargin)
                    put("cu", r.contourUncertain)
                })
            }
        })
        put("bbf", document.brushBlockFraction)
        put("bo", document.brushOpacity)
        put("an", document.analysed)
        put("rv", document.reviewed)
    }.toString()

    /**
     * The document [text] holds, whole and valid. A text that is not one is a failure, never "no document": an edit
     * opened empty in its place shows a picture without the masks the person drew, and the next edit writes over the text.
     */
    @Suppress("TooGenericExceptionCaught") // whatever a damaged text makes fail, answered
    fun decode(text: String): Result<ImageEditDocument> = try {
        val root = Json.parseToJsonElement(text).jsonObject
        if (root.int("v") != VERSION) Result.failure(IllegalStateException("Written by another version"))
        else Result.success(ImageEditDocument(
            strokes = root.getValue("strokes").jsonArray.map { element ->
                val stroke = element.jsonObject
                val numbers = stroke.getValue("p").jsonArray.map { it.jsonPrimitive.floatOrNull ?: error("point") }
                require(numbers.size % 2 == 0)
                EditStroke(numbers.chunked(2) { (x, y) -> EditPoint(x, y) }, stroke.float("d"), stroke.bool("e"))
            },
            regions = root.getValue("regions").jsonArray.map { element ->
                val r = element.jsonObject
                val b = r.getValue("b").jsonArray.map { it.jsonPrimitive.floatOrNull ?: error("bounds") }
                require(b.size == 4)
                EditRegion(
                    id = r.int("id"),
                    bounds = EditBounds(b[0], b[1], b[2], b[3]),
                    style = EditStyle.valueOf(r.getValue("s").jsonPrimitive.content),
                    blockFraction = r.float("bf"),
                    darkness = r.float("dk"),
                    label = (r["lb"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content,
                    confidence = (r["cf"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.floatOrNull,
                    contour = (r["c"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
                        ?.let { MosaicMask.fromBytes(Base64.decode(it)) ?: error("contour") },
                    contourMargin = r.int("cm"),
                    contourUncertain = r.bool("cu"),
                )
            },
            brushBlockFraction = root.float("bbf"),
            brushOpacity = root.float("bo"),
            analysed = root.bool("an"),
            reviewed = root.bool("rv"),
        ).validated())
    } catch (failure: kotlinx.coroutines.CancellationException) {
        throw failure
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.intOrNull ?: error(key)
    private fun JsonObject.float(key: String): Float = getValue(key).jsonPrimitive.floatOrNull?.takeIf { it.isFinite() } ?: error(key)
    private fun JsonObject.bool(key: String): Boolean = getValue(key).jsonPrimitive.booleanOrNull ?: error(key)
}
