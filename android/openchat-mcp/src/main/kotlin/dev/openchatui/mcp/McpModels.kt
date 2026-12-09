package dev.openchatui.mcp

import dev.openchatui.models.JsonValue
import dev.openchatui.models.get
import dev.openchatui.models.jsonString
import dev.openchatui.models.stringValue
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What the server reported during `initialize`. */
public data class McpServerInfo(
    val name: String,
    val version: String? = null,
    val protocolVersion: String,
    /** Usage guidance the server offers for the model. */
    val instructions: String? = null,
)

/** A tool advertised by `tools/list`. */
@Serializable
public data class McpTool(
    val name: String,
    val title: String? = null,
    val description: String? = null,
    val inputSchema: JsonValue = EMPTY_SCHEMA,
    val annotations: JsonValue? = null,
    @SerialName("_meta") val meta: JsonValue? = null,
) {
    /** The human-readable name: `title`, then `annotations.title`, then `name`. */
    public val displayTitle: String
        get() = title?.takeIf { it.isNotEmpty() } ?: annotations?.get("title")?.stringValue?.takeIf { it.isNotEmpty() } ?: name

    /** The MCP Apps UI resource, from `_meta["ui/resourceUri"]` or `_meta.ui.resourceUri`. */
    public val uiResourceUri: String?
        get() = meta?.get("ui/resourceUri")?.stringValue?.takeIf { it.isNotEmpty() }
            ?: meta?.get("ui")?.get("resourceUri")?.stringValue?.takeIf { it.isNotEmpty() }

    public companion object {
        public val EMPTY_SCHEMA: JsonValue = JsonObject(mapOf("type" to JsonPrimitive("object"), "properties" to JsonObject(emptyMap())))
    }
}

/** Contents returned by `resources/read`, or embedded in a tool result. */
@Serializable
public data class McpResourceContents(
    val uri: String,
    val mimeType: String? = null,
    val text: String? = null,
    /** Base64-encoded binary contents. */
    val blob: String? = null,
) {
    /** Text contents, decoding a UTF-8 blob when there's no text. */
    public val textValue: String?
        get() = text ?: blob?.let {
            try {
                String(Base64.getDecoder().decode(it), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    /** Whether the contents are HTML, including MCP Apps' `text/html;profile=mcp-app`. */
    public val isHtml: Boolean
        get() = mimeType?.lowercase()?.startsWith("text/html") == true
}

/** One item in a tool result's `content` array. */
@Serializable
public data class McpContentBlock(
    /** `text`, `image`, `audio`, `resource`, or `resource_link`. */
    val type: String,
    val text: String? = null,
    /** Base64 data for images and audio. */
    val data: String? = null,
    val mimeType: String? = null,
    val uri: String? = null,
    val resource: McpResourceContents? = null,
)

/** The result of `tools/call`. */
@Serializable
public data class McpToolResult(
    val content: List<McpContentBlock> = emptyList(),
    val structuredContent: JsonValue? = null,
    val isError: Boolean = false,
) {
    /** Text sent back to the model: text blocks, embedded text resources, then structured content. */
    public val textOutput: String
        get() {
            val pieces = content.mapNotNull { block ->
                when (block.type) {
                    "text" -> block.text
                    "resource" -> block.resource?.text
                    "resource_link" -> block.uri?.let { "Resource: $it" }
                    "image" -> "[Image]"
                    "audio" -> "[Audio]"
                    else -> null
                }
            }
            val structured = structuredContent
            if (pieces.isEmpty() && structured != null) return structured.jsonString()
            return pieces.joinToString("\n\n")
        }
}

/** Payload of an MCP App artifact: HTML UI returned with a tool result. */
@Serializable
public data class McpAppPayload(
    val title: String,
    val html: String,
    @SerialName("serverID") val serverId: String,
    val serverName: String? = null,
)
