package dev.openchatui.core

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.JsonValue
import dev.openchatui.models.PayloadCoding
import dev.openchatui.models.boolValue
import dev.openchatui.models.card
import dev.openchatui.models.doubleValue
import dev.openchatui.models.get
import dev.openchatui.models.intValue
import dev.openchatui.models.jsonString
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.stringValue
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer

/** A result that shows [payload] as a card and tells the model what was shown. */
public fun <T> CapabilityResult.Companion.card(
    capabilityId: String,
    title: String,
    serializer: SerializationStrategy<T>,
    payload: T,
    summary: String? = null,
): CapabilityResult {
    val artifact = ArtifactItem.card(capabilityId, title, serializer, payload)
    val output = linkedMapOf<String, JsonValue>("status" to JsonPrimitive("shown"), "title" to JsonPrimitive(title))
    if (summary != null) output["summary"] = JsonPrimitive(summary)
    return CapabilityResult(output = JsonObject(output).jsonString(), artifacts = listOf(artifact))
}

public inline fun <reified T> CapabilityResult.Companion.card(
    capabilityId: String,
    title: String,
    payload: T,
    summary: String? = null,
): CapabilityResult = card(capabilityId, title, serializer<T>(), payload, summary)

/** Structured JSON output for the model. */
public fun CapabilityResult.Companion.json(value: JsonValue, artifacts: List<ArtifactItem> = emptyList()): CapabilityResult =
    CapabilityResult(output = value.jsonString(), artifacts = artifacts)

/** A failure the model can read and relay. [message] must be plain language with no technical detail. */
public fun CapabilityResult.Companion.failure(message: String): CapabilityResult =
    CapabilityResult(output = JsonObject(mapOf("error" to JsonPrimitive(message))).jsonString(), isError = true)

/** Reads tool arguments without throwing on malformed JSON. */
public class ToolArguments(json: String) {
    public val value: JsonValue = parseJsonValue(json) ?: JsonObject(emptyMap())

    public fun string(key: String): String? = value[key]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }

    public fun int(key: String): Int? = value[key]?.intValue ?: string(key)?.toIntOrNull()

    public fun double(key: String): Double? = value[key]?.doubleValue ?: string(key)?.toDoubleOrNull()

    public fun bool(key: String): Boolean? = value[key]?.boolValue

    public fun date(key: String): Instant? = string(key)?.let(PayloadCoding::parseDate)

    /** Decodes the whole argument object as a payload type. */
    public fun <T> decode(deserializer: DeserializationStrategy<T>): T = PayloadCoding.decode(deserializer, value)

    public inline fun <reified T> decode(): T = decode(serializer<T>())
}

/** Plain-language phrasing shared by connector approval summaries and tool output. */
public object CapabilityText {
    /** `"Thursday, Dec 10 at 9:00 AM"`. */
    public fun dayAndTime(date: Instant, locale: Locale = Locale.getDefault(), timeZone: ZoneId = ZoneId.systemDefault()): String {
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(timeZone).format(date)
        return plainSpaces("${day(date, locale, timeZone)} at $time")
    }

    /** `"Thursday, Dec 10"`. */
    public fun day(date: Instant, locale: Locale = Locale.getDefault(), timeZone: ZoneId = ZoneId.systemDefault()): String =
        plainSpaces(DateTimeFormatter.ofPattern("EEEE, MMM d", locale).withZone(timeZone).format(date))

    /** CLDR puts narrow no-break spaces before "AM"/"PM"; plain spaces keep model output and logs predictable. */
    internal fun plainSpaces(text: String): String = text.replace(' ', ' ').replace(' ', ' ')

    /** Wraps a user-provided title in quotes, trimmed to a readable length. */
    public fun quoted(text: String, maxLength: Int = 60): String {
        val trimmed = text.trim()
        val count = trimmed.codePointCount(0, trimmed.length)
        val short = if (count > maxLength) {
            trimmed.substring(0, trimmed.offsetByCodePoints(0, maxLength - 1)) + "…"
        } else {
            trimmed
        }
        return "\"$short\""
    }
}
