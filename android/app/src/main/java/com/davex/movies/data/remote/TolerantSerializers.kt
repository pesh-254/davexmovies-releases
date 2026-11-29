package com.davex.movies.data.remote

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The upstream MovieBox payloads (surfaced through Davex's FastAPI) are not
 * type-stable: the same field arrives as a number on one endpoint and a
 * string on another. These serializers absorb that variance so the DTOs
 * stay simple.
 */

/** Accepts a JSON string, number or boolean and exposes it as a String?. */
object TolerantStringSerializer : KSerializer<String?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("TolerantString", PrimitiveKind.STRING).nullable

    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value)
    }

    override fun deserialize(decoder: Decoder): String? {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeString()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> null
            is JsonPrimitive -> element.contentOrNull
            else -> null
        }
    }
}

/** Accepts a JSON int, a numeric string, or a float and exposes it as an Int?. */
object TolerantIntSerializer : KSerializer<Int?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("TolerantInt", PrimitiveKind.INT).nullable

    override fun serialize(encoder: Encoder, value: Int?) {
        if (value == null) encoder.encodeNull() else encoder.encodeInt(value)
    }

    override fun deserialize(decoder: Decoder): Int? {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeInt()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> null
            is JsonPrimitive -> element.intOrNull
                ?: element.contentOrNull?.toDoubleOrNull()?.toInt()
                ?: element.contentOrNull?.toIntOrNull()
            else -> null
        }
    }
}

/** Accepts a JSON array of strings OR a single comma-separated string. */
object StringListSerializer : KSerializer<List<String>> {
    override val descriptor: SerialDescriptor =
        buildClassSerialDescriptor("StringList")

    override fun serialize(encoder: Encoder, value: List<String>) {
        val surrogate = kotlinx.serialization.builtins.ListSerializer(
            kotlinx.serialization.builtins.serializer<String>()
        )
        encoder.encodeSerializableValue(surrogate, value)
    }

    override fun deserialize(decoder: Decoder): List<String> {
        val jsonDecoder = decoder as? JsonDecoder ?: return emptyList()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> emptyList()
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            is JsonPrimitive -> element.contentOrNull
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()
            else -> emptyList()
        }
    }
}
