package dev.openchatui.models

import java.net.URI
import java.net.URISyntaxException
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public enum class MessageRole(public val rawValue: String) {
    @SerialName("system") System("system"),
    @SerialName("developer") Developer("developer"),
    @SerialName("user") User("user"),
    @SerialName("assistant") Assistant("assistant"),
}

@Serializable
public enum class ItemStatus(public val rawValue: String) {
    @SerialName("in_progress") InProgress("in_progress"),
    @SerialName("completed") Completed("completed"),
    @SerialName("incomplete") Incomplete("incomplete"),
    @SerialName("failed") Failed("failed"),
    @SerialName("cancelled") Cancelled("cancelled"),
}

@Serializable
public enum class MessageFeedback {
    @SerialName("positive") Positive,
    @SerialName("negative") Negative,
}

@Serializable
public data class Citation(
    val id: String = newItemId(),
    val title: String,
    val url: String? = null,
    val snippet: String? = null,
    /** UTF-16 offsets into the message text the citation supports, when the provider reports them. */
    val startIndex: Int? = null,
    val endIndex: Int? = null,
) {
    public val domain: String?
        get() = hostWithoutWww(url)
}

internal fun hostWithoutWww(url: String?): String? {
    if (url == null) return null
    val host = try {
        URI(url).host
    } catch (_: URISyntaxException) {
        null
    } ?: return null
    return if (host.startsWith("www.")) host.drop(4) else host
}

@Serializable
public sealed interface MessagePart {
    @Serializable
    @SerialName("text")
    public data class Text(val text: String) : MessagePart

    @Serializable
    @SerialName("image")
    public data class Image(val attachment: ChatAttachment) : MessagePart

    @Serializable
    @SerialName("file")
    public data class File(val attachment: ChatAttachment) : MessagePart

    @Serializable
    @SerialName("audio")
    public data class Audio(val attachment: ChatAttachment) : MessagePart

    @Serializable
    @SerialName("citation")
    public data class Citation(val citation: dev.openchatui.models.Citation) : MessagePart
}

/** The text of a [MessagePart.Text], otherwise `null`. */
public val MessagePart.text: String?
    get() = (this as? MessagePart.Text)?.text

/** The attachment of an image, file, or audio part, otherwise `null`. */
public val MessagePart.attachment: ChatAttachment?
    get() = when (this) {
        is MessagePart.Image -> attachment
        is MessagePart.File -> attachment
        is MessagePart.Audio -> attachment
        is MessagePart.Text, is MessagePart.Citation -> null
    }

/**
 * One entry in a conversation transcript. Each item type implements this directly, so
 * `when (item) { is MessageItem -> ... }` replaces Swift's `case .message(let item)`.
 */
@Serializable
public sealed interface ChatItem {
    public val id: String
}

@Serializable
@SerialName("message")
public data class MessageItem(
    override val id: String = newItemId(),
    val role: MessageRole,
    val parts: List<MessagePart>,
    val status: ItemStatus = ItemStatus.Completed,
    @Serializable(with = InstantSerializer::class)
    val createdAt: Instant = Instant.now(),
    val feedback: MessageFeedback? = null,
    val usage: TokenUsage? = null,
    val finishReason: FinishReason? = null,
    @SerialName("modelID")
    val modelId: String? = null,
) : ChatItem {
    public constructor(
        id: String = newItemId(),
        role: MessageRole,
        text: String,
        status: ItemStatus = ItemStatus.Completed,
        createdAt: Instant = Instant.now(),
    ) : this(id = id, role = role, parts = listOf(MessagePart.Text(text)), status = status, createdAt = createdAt)

    /** All text parts joined in order. */
    public val text: String
        get() = parts.mapNotNull { it.text }.joinToString("")

    public val citations: List<Citation>
        get() = parts.mapNotNull { (it as? MessagePart.Citation)?.citation }

    public val attachments: List<ChatAttachment>
        get() = parts.mapNotNull { it.attachment }

    /** Returns a copy with streamed text appended, merged into the trailing text part when there is one. */
    public fun appendingText(delta: String): MessageItem {
        val last = parts.lastOrNull()
        val updated = if (last is MessagePart.Text) {
            parts.dropLast(1) + MessagePart.Text(last.text + delta)
        } else {
            parts + MessagePart.Text(delta)
        }
        return copy(parts = updated)
    }
}

@Serializable
@SerialName("reasoning")
public data class ReasoningItem(
    override val id: String = newItemId(),
    /** Human-readable reasoning summary paragraphs. */
    val summary: List<String> = emptyList(),
    /** Raw reasoning text, when the provider exposes it. */
    val content: String = "",
    /** Opaque provider blob that must be sent back verbatim in stateless mode. */
    val encryptedContent: String? = null,
    /**
     * The provider's own reasoning item, kept whole so it can go back exactly as received. Some
     * providers sign reasoning in fields outside the standard ones.
     */
    val providerItem: kotlinx.serialization.json.JsonElement? = null,
    val status: ItemStatus = ItemStatus.Completed,
    @Serializable(with = InstantSerializer::class)
    val startedAt: Instant = Instant.now(),
    @Serializable(with = InstantSerializer::class)
    val completedAt: Instant? = null,
) : ChatItem {
    public val summaryText: String
        get() = summary.joinToString("\n\n")

    /** Text the UI may show: the summary if present, otherwise the raw content. */
    public val displayText: String
        get() {
            val trimmedSummary = summaryText.trim()
            return trimmedSummary.ifEmpty { content.trim() }
        }

    /** Reasoning with nothing to show must never render as an empty disclosure row. */
    public val hasVisibleContent: Boolean
        get() = displayText.isNotEmpty()

    public val duration: Duration?
        get() = completedAt?.let { Duration.between(startedAt, it) }
}

@Serializable
public sealed interface ToolOrigin {
    @Serializable
    @SerialName("client")
    public data object Client : ToolOrigin

    @Serializable
    @SerialName("server")
    public data object Server : ToolOrigin

    @Serializable
    @SerialName("mcp")
    public data class Mcp(@SerialName("serverID") val serverId: String) : ToolOrigin

    /**
     * Hosted tools and remote MCP calls run by the provider. Their calls and outputs stay on the
     * server and are never replayed to a model as client function calls.
     */
    public val isServerSide: Boolean
        get() = this != Client
}

@Serializable
public enum class ToolApprovalState {
    @SerialName("notRequired") NotRequired,
    @SerialName("pending") Pending,
    @SerialName("allowedOnce") AllowedOnce,
    @SerialName("allowedAlways") AllowedAlways,
    @SerialName("declined") Declined,

    /** The policy for this tool is [ApprovalPolicy.Never], so the call was refused without asking. */
    @SerialName("blocked") Blocked;

    public val permitsExecution: Boolean
        get() = when (this) {
            NotRequired, AllowedOnce, AllowedAlways -> true
            Pending, Declined, Blocked -> false
        }
}

@Serializable
public enum class ApprovalPolicy {
    @SerialName("alwaysAllow") AlwaysAllow,
    @SerialName("ask") Ask,
    @SerialName("never") Never,
}

@Serializable
public enum class ApprovalDecision {
    @SerialName("allowOnce") AllowOnce,
    @SerialName("allowAlways") AllowAlways,
    @SerialName("decline") Decline,
}

@Serializable
@SerialName("toolCall")
public data class ToolCallItem(
    override val id: String = newItemId(),
    /** Identifier that links the call to its result on the wire. */
    @SerialName("callID")
    val callId: String,
    val name: String,
    @SerialName("argumentsJSON")
    val argumentsJson: String,
    val origin: ToolOrigin = ToolOrigin.Client,
    val status: ItemStatus = ItemStatus.Completed,
    val approval: ToolApprovalState = ToolApprovalState.NotRequired,
    @SerialName("capabilityID")
    val capabilityId: String? = null,
    /** Plain-language description of what the call will do, shown on approval cards. */
    val approvalSummary: String? = null,
    /** The capability's readable name for the tool, such as "Read Scripture Passage". */
    val displayTitle: String? = null,
) : ChatItem {
    public val arguments: JsonValue?
        get() = parseJsonValue(argumentsJson)
}

@Serializable
@SerialName("toolResult")
public data class ToolResultItem(
    override val id: String = newItemId(),
    @SerialName("callID")
    val callId: String,
    val name: String,
    /** Output sent back to the model, usually JSON text. */
    val output: String,
    val isError: Boolean = false,
    @SerialName("artifactIDs")
    val artifactIds: List<String> = emptyList(),
    @Serializable(with = InstantSerializer::class)
    val createdAt: Instant = Instant.now(),
) : ChatItem

@Serializable
public enum class ArtifactKind {
    @SerialName("inlineWidget") InlineWidget,
    @SerialName("artifact") Artifact,
    @SerialName("file") File,
}

@Serializable
public sealed interface ArtifactStorage {
    @Serializable
    @SerialName("inline")
    public data class Inline(val text: String) : ArtifactStorage

    @Serializable
    @SerialName("data")
    public class Data(
        @Serializable(with = Base64ByteArraySerializer::class)
        public val bytes: ByteArray,
    ) : ArtifactStorage {
        override fun equals(other: Any?): Boolean = other is Data && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()

        override fun toString(): String = "Data(${bytes.size} bytes)"
    }

    @Serializable
    @SerialName("url")
    public data class Url(val url: String) : ArtifactStorage
}

@Serializable
@SerialName("artifact")
public data class ArtifactItem(
    override val id: String = newItemId(),
    val kind: ArtifactKind,
    val title: String,
    val mimeType: String,
    val filename: String? = null,
    val storage: ArtifactStorage,
    /** Capability that renders this artifact, for example `cards.weather`. */
    @SerialName("capabilityID")
    val capabilityId: String? = null,
    /** Structured payload for capability renderers. */
    val payload: JsonValue? = null,
    @Serializable(with = InstantSerializer::class)
    val createdAt: Instant = Instant.now(),
) : ChatItem {
    public companion object
}

public val ChatItem.message: MessageItem? get() = this as? MessageItem
public val ChatItem.reasoning: ReasoningItem? get() = this as? ReasoningItem
public val ChatItem.toolCall: ToolCallItem? get() = this as? ToolCallItem
public val ChatItem.toolResult: ToolResultItem? get() = this as? ToolResultItem
public val ChatItem.artifact: ArtifactItem? get() = this as? ArtifactItem

/** Call IDs of server-side tool calls, so transports can leave out their results too. */
public val List<ChatItem>.serverToolCallIds: Set<String>
    get() = mapNotNullTo(mutableSetOf()) { item ->
        (item as? ToolCallItem)?.takeIf { it.origin.isServerSide }?.callId
    }
