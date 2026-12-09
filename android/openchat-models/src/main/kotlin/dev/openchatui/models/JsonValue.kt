package dev.openchatui.models

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs

/**
 * A loosely typed JSON value used for tool arguments, schemas, and provider-specific payloads.
 *
 * This is `kotlinx.serialization`'s [JsonElement]; the helpers below mirror the Swift `JSONValue`
 * accessors so call sites read the same on both platforms.
 */
public typealias JsonValue = JsonElement

private val strictJson: Json = Json

/** Object member lookup. `null` for missing keys and non-objects. */
public operator fun JsonElement.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)

/** Array element lookup. `null` when out of range or for non-arrays. */
public operator fun JsonElement.get(index: Int): JsonElement? = (this as? JsonArray)?.getOrNull(index)

public val JsonElement.stringValue: String?
    get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

public val JsonElement.doubleValue: Double?
    get() = (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.doubleOrNull

public val JsonElement.intValue: Int?
    get() {
        val value = doubleValue ?: return null
        if (!value.isFinite() || abs(value) >= Int.MAX_VALUE.toDouble()) return null
        return value.toInt()
    }

public val JsonElement.boolValue: Boolean?
    get() = (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.booleanOrNull

public val JsonElement.arrayValue: List<JsonElement>?
    get() = this as? JsonArray

public val JsonElement.objectValue: Map<String, JsonElement>?
    get() = this as? JsonObject

public val JsonElement.isNull: Boolean
    get() = this is JsonNull

/** Parses JSON text. Returns `null` for malformed input instead of throwing. */
public fun parseJsonValue(text: String): JsonElement? {
    if (text.isBlank()) return null
    return try {
        strictJson.parseToJsonElement(text)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Parses UTF-8 JSON bytes. Returns `null` for malformed input, including invalid UTF-8. */
public fun parseJsonValue(bytes: ByteArray): JsonElement? {
    val decoder = Charsets.UTF_8.newDecoder()
    val text = try {
        decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        return null
    }
    return parseJsonValue(text)
}

/**
 * Compact JSON text with sorted keys so output is deterministic. Integral numbers within the
 * exactly representable range are written without a fraction, so `3.0` becomes `3`.
 */
public fun JsonElement.jsonString(): String = StringBuilder().also { writeSorted(this, it) }.toString()

private const val MAX_EXACT_INTEGER = 9_007_199_254_740_992.0

private fun writeSorted(value: JsonElement, out: StringBuilder) {
    when (value) {
        is JsonNull -> out.append("null")
        is JsonPrimitive -> {
            if (value.isString) {
                out.append(value.toString())
            } else if (value.booleanOrNull != null) {
                out.append(value.content)
            } else {
                val number = value.doubleOrNull
                if (number != null && number.isFinite() && Math.rint(number) == number && abs(number) < MAX_EXACT_INTEGER) {
                    out.append(number.toLong())
                } else {
                    out.append(value.content)
                }
            }
        }
        is JsonArray -> {
            out.append('[')
            value.forEachIndexed { index, element ->
                if (index > 0) out.append(',')
                writeSorted(element, out)
            }
            out.append(']')
        }
        is JsonObject -> {
            out.append('{')
            value.keys.sorted().forEachIndexed { index, key ->
                if (index > 0) out.append(',')
                out.append(JsonPrimitive(key).toString()).append(':')
                writeSorted(value.getValue(key), out)
            }
            out.append('}')
        }
    }
}

/** Builds a JSON object from pairs, mirroring Swift's dictionary literal. */
public fun jsonObjectOf(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(linkedMapOf(*pairs))

/** Builds a JSON array, mirroring Swift's array literal. */
public fun jsonArrayOf(vararg elements: JsonElement): JsonArray = JsonArray(elements.toList())

/** A JSON string, number, or boolean primitive, or `null`. */
public fun jsonOf(value: String?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)

public fun jsonOf(value: Number?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)

public fun jsonOf(value: Boolean?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)
