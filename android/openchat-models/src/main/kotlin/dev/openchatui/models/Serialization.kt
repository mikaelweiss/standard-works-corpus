package dev.openchatui.models

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * The one JSON configuration used for persistence and payload decoding.
 *
 * Unknown keys are ignored so newer files and provider payloads still decode, and `null`
 * optionals are left out of the output.
 */
public val OpenChatJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/** Encodes a [UUID] as its string form. */
public object UuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.openchatui.models.UUID", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): UUID {
        val text = decoder.decodeString()
        return try {
            UUID.fromString(text)
        } catch (error: IllegalArgumentException) {
            throw SerializationException("Invalid UUID: $text", error)
        }
    }
}

/**
 * Encodes an [Instant] as an ISO 8601 string, keeping fractional seconds.
 *
 * Decoding also accepts plain `yyyy-MM-dd` dates (midnight UTC) and bare numbers, which are read
 * as seconds since 2001-01-01, the format Foundation's default `JSONEncoder` writes on iOS.
 */
public object InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.openchatui.models.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeString(DateTimeFormatter.ISO_INSTANT.format(value))
    }

    override fun deserialize(decoder: Decoder): Instant {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            val primitive = element as? JsonPrimitive ?: throw SerializationException("Expected a date, found $element")
            if (!primitive.isString) {
                val seconds = primitive.doubleOrNull ?: throw SerializationException("Expected a date, found $primitive")
                return referenceDateInstant(seconds)
            }
            return parseDateOrThrow(primitive.content)
        }
        return parseDateOrThrow(decoder.decodeString())
    }

    private fun parseDateOrThrow(text: String): Instant =
        PayloadCoding.parseDate(text) ?: throw SerializationException("Unrecognized date: $text")

    /** 2001-01-01T00:00:00Z, the epoch of Foundation's `timeIntervalSinceReferenceDate`. */
    private const val REFERENCE_EPOCH_SECONDS = 978_307_200L

    internal fun referenceDateInstant(seconds: Double): Instant {
        val whole = Math.floor(seconds).toLong()
        val nanos = ((seconds - whole) * 1_000_000_000).toLong()
        return Instant.ofEpochSecond(REFERENCE_EPOCH_SECONDS + whole, nanos)
    }
}

/** Encodes bytes as a standard Base64 string, matching how Foundation encodes `Data`. */
public object Base64ByteArraySerializer : KSerializer<ByteArray> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.openchatui.models.Base64Bytes", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ByteArray) {
        encoder.encodeString(Base64.getEncoder().encodeToString(value))
    }

    override fun deserialize(decoder: Decoder): ByteArray {
        val text = decoder.decodeString()
        return try {
            Base64.getDecoder().decode(text)
        } catch (error: IllegalArgumentException) {
            throw SerializationException("Invalid Base64 data", error)
        }
    }
}

internal fun parseIsoDate(text: String): Instant? {
    try {
        return OffsetDateTime.parse(text).toInstant()
    } catch (_: DateTimeParseException) {
    }
    try {
        return LocalDate.parse(text).atStartOfDay().toInstant(ZoneOffset.UTC)
    } catch (_: DateTimeParseException) {
    }
    return null
}

/** A new random item identifier in the same uppercase UUID form iOS uses. */
public fun newItemId(): String = UUID.randomUUID().toString().uppercase()
