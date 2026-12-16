package com.fetch.tv.data.remote.dto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * How addon responses (manifests, catalogs, metas, streams, subtitles) are read.
 *
 * Addons are loose about types, and the DTOs were read by Moshi for years, so these keep Moshi's
 * rules: unknown keys are skipped; a string field takes a number as its text; a whole-number field
 * takes `12`, `12.0`, `1e1` or `"12"`, but not `12.5`; a boolean field takes only `true`/`false`;
 * an `Any?` field gets String, Double, Boolean, Map or List, as Moshi's Object adapter gave. A
 * value that breaks those rules, or a `null` for a field that can't hold one, fails the response,
 * as it did. `AddonDtoParityTest` holds this to Moshi over saved addon responses.
 *
 * One deliberate difference: a `null` inside a list or map whose elements can't be null
 * (`"streams":[null]`, `"genres":["Drama",null]`) is dropped ([SkipNullsListSerializer],
 * [SkipNullValuesMapSerializer]). Moshi put it in anyway, against the Kotlin type, so it crashed or
 * showed "null" wherever it was used.
 */
val addonJson: Json = Json {
    ignoreUnknownKeys = true
}

/** The JSON primitive behind a value, or a failure for an object, an array or (for non-null fields) `null`. */
private fun Decoder.primitive(what: String): JsonPrimitive {
    val element = (this as? JsonDecoder)?.decodeJsonElement()
        ?: throw SerializationException("Addon DTOs are read only from JSON")
    if (element is JsonNull) throw SerializationException("Expected $what but was null")
    return element as? JsonPrimitive ?: throw SerializationException("Expected $what but was $element")
}

private fun JsonPrimitive.isBooleanLiteral() = !isString && booleanOrNull != null

/** Moshi's `nextString()`: a string, or a number as written. */
object MoshiStringSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("addon.String", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): String {
        val value = decoder.primitive("a string")
        if (value.isBooleanLiteral()) throw SerializationException("Expected a string but was ${value.content}")
        return value.content
    }
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}

/** Moshi's `nextDouble()`: a number, or a string holding one; never NaN or an infinity. */
object MoshiDoubleSerializer : KSerializer<Double> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("addon.Double", PrimitiveKind.DOUBLE)
    override fun deserialize(decoder: Decoder): Double {
        val value = decoder.primitive("a number")
        if (value.isBooleanLiteral()) throw SerializationException("Expected a number but was ${value.content}")
        val number = value.content.trim().toDoubleOrNull()
            ?: throw SerializationException("Expected a number but was ${value.content}")
        if (number.isNaN() || number.isInfinite()) throw SerializationException("JSON forbids NaN and infinities: $number")
        return number
    }
    override fun serialize(encoder: Encoder, value: Double) = encoder.encodeDouble(value)
}

/** Moshi's Float adapter: [MoshiDoubleSerializer]'s number, narrowed; one too big for a Float is refused. */
object MoshiFloatSerializer : KSerializer<Float> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("addon.Float", PrimitiveKind.FLOAT)
    override fun deserialize(decoder: Decoder): Float {
        val number = MoshiDoubleSerializer.deserialize(decoder).toFloat()
        if (number.isInfinite()) throw SerializationException("JSON forbids NaN and infinities: $number")
        return number
    }
    override fun serialize(encoder: Encoder, value: Float) = encoder.encodeFloat(value)
}

/** Moshi's `nextLong()`: a whole number, as `12`, `12.0`, `1e1` or `"12"`. */
object MoshiLongSerializer : KSerializer<Long> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("addon.Long", PrimitiveKind.LONG)
    override fun deserialize(decoder: Decoder): Long {
        val value = decoder.primitive("a whole number")
        if (value.isBooleanLiteral()) throw SerializationException("Expected a whole number but was ${value.content}")
        return wholeNumber(value.content, Long.MIN_VALUE.toDouble(), Long.MAX_VALUE.toDouble())
            ?: throw SerializationException("Expected a whole number but was ${value.content}")
    }
    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)
}

/** Moshi's `nextInt()`: a whole number in Int's range, as `12`, `12.0`, `1e1` or `"12"`. */
object MoshiIntSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("addon.Int", PrimitiveKind.INT)
    override fun deserialize(decoder: Decoder): Int {
        val value = decoder.primitive("a whole number")
        if (value.isBooleanLiteral()) throw SerializationException("Expected a whole number but was ${value.content}")
        return wholeNumber(value.content, Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble())?.toInt()
            ?: throw SerializationException("Expected a whole number but was ${value.content}")
    }
    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(value)
}

/** [text] as a whole number within [min]..[max], written plainly or as a double with no fraction. */
private fun wholeNumber(text: String, min: Double, max: Double): Long? {
    text.toLongOrNull()?.let { return it.takeIf { long -> long.toDouble() in min..max } }
    val double = text.trim().toDoubleOrNull() ?: return null
    if (double.isNaN() || double.isInfinite() || double % 1.0 != 0.0 || double !in min..max) return null
    return double.toLong()
}

/** Moshi's `nextBoolean()`: only the literals `true` and `false`. */
object MoshiBooleanSerializer : KSerializer<Boolean> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("addon.Boolean", PrimitiveKind.BOOLEAN)
    override fun deserialize(decoder: Decoder): Boolean {
        val value = decoder.primitive("a boolean")
        if (value.isString) throw SerializationException("Expected a boolean but was \"${value.content}\"")
        return value.booleanOrNull ?: throw SerializationException("Expected a boolean but was ${value.content}")
    }
    override fun serialize(encoder: Encoder, value: Boolean) = encoder.encodeBoolean(value)
}

/**
 * An untyped value, as Moshi's Object adapter reads it: String, Double (every number), Boolean,
 * Map<String, Any?> (in key order), List<Any?>, or null inside a map or list.
 */
object MoshiAnySerializer : KSerializer<Any> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("addon.Any", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): Any {
        val element = (decoder as? JsonDecoder)?.decodeJsonElement()
            ?: throw SerializationException("Addon DTOs are read only from JSON")
        return element.toMoshiValue() ?: throw SerializationException("Expected a value but was null")
    }
    override fun serialize(encoder: Encoder, value: Any) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("Addon DTOs are written only as JSON")
        json.encodeJsonElement(value.toJsonElement())
    }
}

private fun JsonElement.toMoshiValue(): Any? = when (this) {
    JsonNull -> null
    is JsonObject -> entries.associateTo(LinkedHashMap()) { (key, value) -> key to value.toMoshiValue() }
    is JsonArray -> map { it.toMoshiValue() }
    is JsonPrimitive -> when {
        isString -> content
        isBooleanLiteral() -> booleanOrNull
        else -> content.toDouble()
    }
}

private fun Any?.toJsonElement(): JsonElement = when (this) {
    null -> JsonNull
    is String -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Map<*, *> -> JsonObject(entries.associate { (key, value) -> key.toString() to value.toJsonElement() })
    is List<*> -> JsonArray(map { it.toJsonElement() })
    else -> throw SerializationException("Can't write ${this::class} as JSON")
}

/** A list read as Moshi would, except that `null` entries, which the element type can't hold, are dropped. */
class SkipNullsListSerializer<T : Any>(element: KSerializer<T>) : KSerializer<List<T>> {
    private val withNulls = ListSerializer(element.nullable)
    private val written = ListSerializer(element)
    override val descriptor: SerialDescriptor = withNulls.descriptor
    override fun deserialize(decoder: Decoder): List<T> = withNulls.deserialize(decoder).filterNotNull()
    override fun serialize(encoder: Encoder, value: List<T>) = written.serialize(encoder, value)
}

/** A map with string keys read as Moshi would, except that `null` values, which the value type can't hold, are dropped. */
class SkipNullValuesMapSerializer<V : Any>(@Suppress("UNUSED_PARAMETER") key: KSerializer<String>, value: KSerializer<V>) :
    KSerializer<Map<String, V>> {
    private val withNulls = MapSerializer(String.serializer(), value.nullable)
    private val written = MapSerializer(String.serializer(), value)
    override val descriptor: SerialDescriptor = withNulls.descriptor
    override fun deserialize(decoder: Decoder): Map<String, V> =
        withNulls.deserialize(decoder).entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap(LinkedHashMap())
    override fun serialize(encoder: Encoder, value: Map<String, V>) = written.serialize(encoder, value)
}
