package dev.openchatui.models

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A typed builder for the JSON Schema subset used by function tools. */
@Serializable(with = JsonSchemaValueSerializer::class)
public sealed class JsonSchemaValue {
    public data class Object(
        val properties: Map<kotlin.String, JsonSchemaValue>,
        val required: List<kotlin.String> = emptyList(),
        val description: kotlin.String? = null,
    ) : JsonSchemaValue()

    public data class String(
        val description: kotlin.String? = null,
        val enumValues: List<kotlin.String>? = null,
    ) : JsonSchemaValue()

    public data class Number(val description: kotlin.String? = null) : JsonSchemaValue()

    public data class Integer(val description: kotlin.String? = null) : JsonSchemaValue()

    public data class Boolean(val description: kotlin.String? = null) : JsonSchemaValue()

    public data class Array(val items: JsonSchemaValue, val description: kotlin.String? = null) : JsonSchemaValue()

    /** Escape hatch for schema features the typed cases do not model. */
    public data class Raw(val value: JsonValue) : JsonSchemaValue()

    public val jsonValue: JsonValue
        get() = when (this) {
            is Object -> {
                val fields = linkedMapOf<kotlin.String, JsonElement>(
                    "type" to JsonPrimitive("object"),
                    "properties" to JsonObject(properties.mapValues { it.value.jsonValue }),
                    "additionalProperties" to JsonPrimitive(false),
                    "required" to JsonArray(required.map(::JsonPrimitive)),
                )
                description?.let { fields["description"] = JsonPrimitive(it) }
                JsonObject(fields)
            }
            is String -> {
                val fields = linkedMapOf<kotlin.String, JsonElement>("type" to JsonPrimitive("string"))
                description?.let { fields["description"] = JsonPrimitive(it) }
                enumValues?.let { values -> fields["enum"] = JsonArray(values.map(::JsonPrimitive)) }
                JsonObject(fields)
            }
            is Number -> primitive("number", description)
            is Integer -> primitive("integer", description)
            is Boolean -> primitive("boolean", description)
            is Array -> {
                val fields = linkedMapOf("type" to JsonPrimitive("array"), "items" to items.jsonValue)
                description?.let { fields["description"] = JsonPrimitive(it) }
                JsonObject(fields)
            }
            is Raw -> value
        }

    private fun primitive(type: kotlin.String, description: kotlin.String?): JsonValue {
        val fields = linkedMapOf<kotlin.String, JsonElement>("type" to JsonPrimitive(type))
        description?.let { fields["description"] = JsonPrimitive(it) }
        return JsonObject(fields)
    }
}

/** Encodes the schema as plain JSON Schema; decoding yields [JsonSchemaValue.Raw]. */
internal object JsonSchemaValueSerializer : KSerializer<JsonSchemaValue> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun serialize(encoder: Encoder, value: JsonSchemaValue) {
        encoder.encodeSerializableValue(JsonElement.serializer(), value.jsonValue)
    }

    override fun deserialize(decoder: Decoder): JsonSchemaValue =
        JsonSchemaValue.Raw(decoder.decodeSerializableValue(JsonElement.serializer()))
}

/** A function tool exposed to the model. */
@Serializable
public data class ChatToolDefinition(
    val name: String,
    val description: String,
    val parameters: JsonSchemaValue = JsonSchemaValue.Object(properties = emptyMap()),
    val strict: Boolean = false,
    /** The tool only reads data and changes nothing, which lets connectors set read access apart from write access. */
    val isReadOnly: Boolean = false,
) {
    public val id: String
        get() = name

    /** A copy marked as only reading data. */
    public fun readOnly(): ChatToolDefinition = copy(isReadOnly = true)
}
