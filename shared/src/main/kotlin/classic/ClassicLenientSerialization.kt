package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.Logger
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder

/**
 * A list serializer whose JSON decoding drops only the elements it cannot read
 * (for example an NG rule whose kind was added by a newer build) instead of
 * failing the whole persisted document. Encoding is the ordinary list form.
 */
open class LenientListSerializer<T>(
    private val elementSerializer: KSerializer<T>,
    private val label: String
) : KSerializer<List<T>> {
    private val delegate = ListSerializer(elementSerializer)
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: List<T>) = delegate.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<T> {
        val jsonDecoder = decoder as? JsonDecoder ?: return delegate.deserialize(decoder)
        val array = jsonDecoder.decodeJsonElement() as? JsonArray
            ?: throw SerializationException("Expected a JSON array for $label")
        var dropped = 0
        val decoded = array.mapNotNull { element ->
            try {
                jsonDecoder.json.decodeFromJsonElement(elementSerializer, element)
            } catch (error: SerializationException) {
                dropped++
                null
            } catch (error: IllegalArgumentException) {
                dropped++
                null
            }
        }
        if (dropped > 0) Logger.w("CompatibilityPersistence", "Dropped $dropped unreadable $label")
        return decoded
    }
}

internal const val UNREADABLE_COMPATIBILITY_PAYLOAD_PREFIX = "compatibility/unreadable_compatibility_state-"
