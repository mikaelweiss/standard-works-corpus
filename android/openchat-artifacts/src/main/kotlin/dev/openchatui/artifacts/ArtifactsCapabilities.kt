package dev.openchatui.artifacts

import dev.openchatui.core.CapabilityContext
import dev.openchatui.core.CapabilityResult
import dev.openchatui.core.ChatCapability
import dev.openchatui.core.ToolArguments
import dev.openchatui.core.card
import dev.openchatui.core.failure
import dev.openchatui.core.json
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactPayload
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.CapabilityId
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.FilePayload
import dev.openchatui.models.InteractiveWidgetPayload
import dev.openchatui.models.JsonSchemaValue
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.PayloadCoding
import dev.openchatui.models.get
import dev.openchatui.models.jsonObjectOf
import dev.openchatui.models.newItemId
import dev.openchatui.models.stringValue
import java.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonPrimitive

/** Creates artifacts: HTML pages, SVG images, Markdown documents, and code, opened in a full-screen viewer. */
public class ArtifactsCapability : ChatCapability {
    override val id: String = CapabilityId.ARTIFACT
    override val displayName: String = "Artifacts"
    override val systemImage: String = "doc.richtext"
    override val defaultApprovalPolicy: ApprovalPolicy = ApprovalPolicy.AlwaysAllow

    override val tools: List<ChatToolDefinition> = listOf(
        ChatToolDefinition(
            name = TOOL_NAME,
            description = "Create a standalone artifact the person can open full screen, share, and rename: an HTML page, an SVG image, " +
                "a Markdown document, or a code file. HTML must be self-contained, with inline CSS and JavaScript and no external resources.",
            parameters = JsonSchemaValue.Object(
                properties = linkedMapOf(
                    "title" to JsonSchemaValue.String("Short, specific title."),
                    "contentType" to JsonSchemaValue.String("Kind of content.", listOf("html", "svg", "markdown", "code")),
                    "content" to JsonSchemaValue.String("The full content."),
                    "language" to JsonSchemaValue.String("Programming language, for code only."),
                ),
                required = listOf("title", "contentType", "content"),
            ),
        ),
    )

    override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult {
        if (toolName != TOOL_NAME) return CapabilityResult.failure("This tool isn't available.")
        val payload = try {
            ToolArguments(argumentsJson).decode<ArtifactPayload>()
        } catch (error: SerializationException) {
            log.error("create_artifact arguments failed to decode: $error")
            return CapabilityResult.failure("The artifact couldn't be created because some details were missing.")
        } catch (error: IllegalArgumentException) {
            log.error("create_artifact arguments failed to decode: $error")
            return CapabilityResult.failure("The artifact couldn't be created because some details were missing.")
        }
        val title = payload.title.trim()
        if (title.isEmpty() || payload.content.isEmpty()) return CapabilityResult.failure("The artifact couldn't be created because it was empty.")
        if (payload.content.toByteArray(Charsets.UTF_8).size > MAXIMUM_CONTENT_LENGTH) {
            return CapabilityResult.failure("The artifact is too large to show here.")
        }
        val cleaned = payload.copy(title = title)
        val artifact = makeArtifact(cleaned)
        val contentType = ArtifactPayload.ContentType.serializer().descriptor.getElementName(cleaned.contentType.ordinal)
        return CapabilityResult.json(
            jsonObjectOf("status" to JsonPrimitive("created"), "title" to JsonPrimitive(title), "contentType" to JsonPrimitive(contentType)),
            listOf(artifact),
        )
    }

    public companion object {
        public const val TOOL_NAME: String = "create_artifact"

        /** Larger content is refused so a runaway reply can't fill memory. */
        public const val MAXIMUM_CONTENT_LENGTH: Int = 2_000_000

        private val log = OpenChatLog("Artifacts.Capability")

        public fun makeArtifact(payload: ArtifactPayload, id: String = newItemId()): ArtifactItem = ArtifactItem(
            id = id,
            kind = ArtifactKind.Artifact,
            title = payload.title,
            mimeType = ArtifactDocument.mimeType(payload.contentType),
            storage = ArtifactStorage.Inline(payload.content),
            capabilityId = CapabilityId.ARTIFACT,
            payload = PayloadCoding.encode(payload),
        )
    }
}

/** Shows interactive HTML mini-apps inline in the chat, in a sandboxed web view. */
public class WidgetsCapability : ChatCapability {
    override val id: String = CapabilityId.INTERACTIVE_WIDGET
    override val displayName: String = "Interactive widgets"
    override val systemImage: String = "square.grid.2x2"
    override val defaultApprovalPolicy: ApprovalPolicy = ApprovalPolicy.AlwaysAllow

    override val tools: List<ChatToolDefinition> = listOf(
        ChatToolDefinition(
            name = TOOL_NAME,
            description = "Show a small interactive tool inline in the chat, such as a calculator or a chart with sliders. " +
                "Use self-contained HTML with inline CSS and JavaScript and no network requests. The page can call " +
                "window.openChatUI.sendFollowUp(text) to send a message for the person, window.openChatUI.copy(text) to copy text, " +
                "and window.openChatUI.resize(height) to change its height. Use a transparent background and light text.",
            parameters = JsonSchemaValue.Object(
                properties = linkedMapOf(
                    "title" to JsonSchemaValue.String("Short title shown above the widget."),
                    "html" to JsonSchemaValue.String("Complete, self-contained HTML document."),
                    "height" to JsonSchemaValue.Number("Starting height in points, from 60 to 2000."),
                    "allowsFollowUp" to JsonSchemaValue.Boolean("Whether the widget may send follow-up messages."),
                ),
                required = listOf("title", "html"),
            ),
        ),
    )

    override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult {
        if (toolName != TOOL_NAME) return CapabilityResult.failure("This tool isn't available.")
        val arguments = ToolArguments(argumentsJson)
        val title = arguments.string("title")
        val html = arguments.string("html")
        if (title == null || html == null) return CapabilityResult.failure("The widget couldn't be shown because some details were missing.")
        if (html.toByteArray(Charsets.UTF_8).size > MAXIMUM_HTML_LENGTH) return CapabilityResult.failure("The widget is too large to show here.")
        val height = (arguments.double("height") ?: 320.0).takeIf { it.isFinite() }?.coerceIn(WidgetBridgeMessage.HEIGHT_RANGE) ?: 320.0
        val payload = InteractiveWidgetPayload(title, html, height, arguments.bool("allowsFollowUp") ?: true)
        return CapabilityResult.card(CapabilityId.INTERACTIVE_WIDGET, title, payload)
    }

    public companion object {
        public const val TOOL_NAME: String = "show_widget"
        public const val MAXIMUM_HTML_LENGTH: Int = 512_000
    }
}

/** Why a file couldn't be created. Each case maps to plain-language copy for the model. */
public enum class FileCreationFailure(public val message: String) {
    MissingName("The file needs a name."),
    MissingContent("The file couldn't be created because it was empty."),
    InvalidEncoding("The file contents couldn't be read."),
    TooLarge("That file is too large. Files can be up to 5 MB."),
}

public class FileCreationException(public val failure: FileCreationFailure) : Exception(failure.message)

/** Creates downloadable files (CSV, JSON, text, and others) shown as file cards with preview and Share. */
public class FilesCapability : ChatCapability {
    override val id: String = CapabilityId.FILE
    override val displayName: String = "Files"
    override val systemImage: String = "doc"
    override val defaultApprovalPolicy: ApprovalPolicy = ApprovalPolicy.AlwaysAllow

    override val tools: List<ChatToolDefinition> = listOf(
        ChatToolDefinition(
            name = TOOL_NAME,
            description = "Create a file the person can preview and save, such as a CSV export, JSON data, or a text document. " +
                "Provide UTF-8 text in `text`, or binary data as base64 in `base64Data`. Files can be up to 5 MB.",
            parameters = JsonSchemaValue.Object(
                properties = linkedMapOf(
                    "filename" to JsonSchemaValue.String("File name with extension, for example \"report.csv\"."),
                    "mimeType" to JsonSchemaValue.String("MIME type. Inferred from the extension when omitted."),
                    "text" to JsonSchemaValue.String("File contents as UTF-8 text."),
                    "base64Data" to JsonSchemaValue.String("File contents as base64, for binary files."),
                ),
                required = listOf("filename"),
            ),
        ),
    )

    override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult {
        if (toolName != TOOL_NAME) return CapabilityResult.failure("This tool isn't available.")
        val arguments = ToolArguments(argumentsJson)
        return try {
            val artifact = makeFileArtifact(
                rawName = arguments.string("filename") ?: "",
                mimeType = arguments.string("mimeType"),
                text = arguments.value["text"]?.stringValue,
                base64Data = arguments.string("base64Data"),
            )
            val size = (artifact.storage as? ArtifactStorage.Data)?.bytes?.size ?: 0
            CapabilityResult.json(
                jsonObjectOf(
                    "status" to JsonPrimitive("created"),
                    "filename" to JsonPrimitive(artifact.filename ?: artifact.title),
                    "bytes" to JsonPrimitive(size),
                ),
                listOf(artifact),
            )
        } catch (error: FileCreationException) {
            CapabilityResult.failure(error.failure.message)
        }
    }

    public companion object {
        public const val TOOL_NAME: String = "create_file"
        public const val MAXIMUM_BYTES: Int = 5 * 1_024 * 1_024
        internal const val MAXIMUM_FILENAME_LENGTH = 120

        /** Validates and packages file contents. Text wins over base64 when both are given. */
        public fun makeFileArtifact(rawName: String, mimeType: String?, text: String?, base64Data: String?, id: String = newItemId()): ArtifactItem {
            val filename = sanitizedFilename(rawName) ?: throw FileCreationException(FileCreationFailure.MissingName)
            val data: ByteArray = when {
                !text.isNullOrEmpty() -> text.toByteArray(Charsets.UTF_8)
                !base64Data.isNullOrEmpty() -> decodeBase64(base64Data) ?: throw FileCreationException(FileCreationFailure.InvalidEncoding)
                else -> throw FileCreationException(FileCreationFailure.MissingContent)
            }
            if (data.isEmpty()) throw FileCreationException(FileCreationFailure.MissingContent)
            if (data.size > MAXIMUM_BYTES) throw FileCreationException(FileCreationFailure.TooLarge)
            val type = mimeType?.let(::validMimeType) ?: FileTypes.mimeType(filename)
            return ArtifactItem(
                id = id,
                kind = ArtifactKind.File,
                title = filename,
                mimeType = type,
                filename = filename,
                storage = ArtifactStorage.Data(data),
                capabilityId = CapabilityId.FILE,
                payload = PayloadCoding.encode(FilePayload(filename = filename, mimeType = type)),
            )
        }

        /** Base64 with whitespace and line breaks ignored. `null` for anything that isn't valid Base64. */
        internal fun decodeBase64(text: String): ByteArray? {
            val compact = text.filterNot { it.isWhitespace() }
            if (compact.isEmpty() || compact.length % 4 != 0) return null
            return try {
                Base64.getDecoder().decode(compact)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /**
         * The last path component with path separators, control characters, reserved characters,
         * and leading dots removed, capped at 120 characters with the extension kept. `null` if nothing is left.
         */
        public fun sanitizedFilename(raw: String): String? {
            val lastComponent = raw.split('/', '\\').lastOrNull { it.isNotEmpty() } ?: ""
            var cleaned = buildString {
                lastComponent.codePoints().forEach { codePoint ->
                    val forbidden = codePoint.toChar() in ":*?\"<>|" && codePoint < 0x80 ||
                        Character.isISOControl(codePoint) ||
                        Character.getType(codePoint) == Character.LINE_SEPARATOR.toInt() ||
                        Character.getType(codePoint) == Character.PARAGRAPH_SEPARATOR.toInt()
                    if (!forbidden) appendCodePoint(codePoint)
                }
            }.trim(' ', '\t')
            cleaned = cleaned.trimStart('.').trim(' ', '\t')
            if (cleaned.isEmpty()) return null
            if (cleaned.codePointCount(0, cleaned.length) <= MAXIMUM_FILENAME_LENGTH) return cleaned
            val dot = cleaned.lastIndexOf('.')
            if (dot >= 0 && cleaned.length - dot <= 16) {
                val extension = cleaned.substring(dot)
                val base = cleaned.substring(0, dot).take(MAXIMUM_FILENAME_LENGTH - extension.length)
                return base + extension
            }
            return cleaned.take(MAXIMUM_FILENAME_LENGTH)
        }

        internal fun validMimeType(value: String): String? {
            val trimmed = value.trim().lowercase()
            val parts = trimmed.split("/")
            val allowed = "abcdefghijklmnopqrstuvwxyz0123456789.+-_".toSet()
            if (parts.size != 2 || !parts.all { part -> part.isNotEmpty() && part.all { it in allowed } }) return null
            return trimmed
        }
    }
}
