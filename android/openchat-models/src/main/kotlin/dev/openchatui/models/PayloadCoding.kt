package dev.openchatui.models

import java.time.Instant
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.serializer

/**
 * Converts capability payloads to and from [JsonValue] and tool-argument JSON.
 *
 * Dates encode as ISO 8601 strings. Decoding accepts ISO 8601 date-times, plain `yyyy-MM-dd`
 * dates, and numeric Foundation reference dates, since models write dates as text and iOS
 * fixtures store them as numbers.
 */
public object PayloadCoding {
    /** Payload JSON: unknown keys are ignored and `null` for a defaulted field falls back to the default. */
    public val json: Json = Json(OpenChatJson) {
        coerceInputValues = true
    }

    public inline fun <reified T> encode(payload: T): JsonValue = encode(serializer<T>(), payload)

    /** Encodes a payload, or returns JSON `null` if it can't be encoded. */
    public fun <T> encode(serializer: SerializationStrategy<T>, payload: T): JsonValue = try {
        json.encodeToJsonElement(serializer, payload)
    } catch (_: SerializationException) {
        JsonNull
    }

    public inline fun <reified T> decode(value: JsonValue): T = decode(serializer<T>(), value)

    public inline fun <reified T> decode(text: String): T = decode(serializer<T>(), text)

    /** Throws [SerializationException] (or [IllegalArgumentException]) when [value] doesn't match. */
    public fun <T> decode(deserializer: DeserializationStrategy<T>, value: JsonValue): T =
        json.decodeFromJsonElement(deserializer, value)

    public fun <T> decode(deserializer: DeserializationStrategy<T>, text: String): T =
        json.decodeFromString(deserializer, text)

    /** Parses ISO 8601 date-times (with or without fractional seconds) and plain `yyyy-MM-dd` dates. */
    public fun parseDate(text: String): Instant? = parseIsoDate(text.trim())
}

/** An inline card artifact rendered by the module that registered [capabilityId]. */
public fun <T> ArtifactItem.Companion.card(
    capabilityId: String,
    title: String,
    serializer: SerializationStrategy<T>,
    payload: T,
    id: String = newItemId(),
): ArtifactItem {
    val json = PayloadCoding.encode(serializer, payload)
    return ArtifactItem(
        id = id,
        kind = ArtifactKind.InlineWidget,
        title = title,
        mimeType = "application/json",
        storage = ArtifactStorage.Inline(json.jsonString()),
        capabilityId = capabilityId,
        payload = json,
    )
}

public inline fun <reified T> ArtifactItem.Companion.card(
    capabilityId: String,
    title: String,
    payload: T,
    id: String = newItemId(),
): ArtifactItem = card(capabilityId, title, serializer<T>(), payload, id)

/** Decodes [ArtifactItem.payload], falling back to inline JSON storage. */
public fun <T> ArtifactItem.decodePayload(deserializer: DeserializationStrategy<T>): T {
    payload?.let { return PayloadCoding.decode(deserializer, it) }
    val storage = storage
    if (storage is ArtifactStorage.Inline) return PayloadCoding.decode(deserializer, storage.text)
    throw SerializationException("Artifact has no payload")
}

public inline fun <reified T> ArtifactItem.decodePayload(): T = decodePayload(serializer<T>())
