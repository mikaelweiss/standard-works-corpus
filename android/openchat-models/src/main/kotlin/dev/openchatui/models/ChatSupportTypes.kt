package dev.openchatui.models

import java.util.Base64
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable
public class ChatAttachment(
    @Serializable(with = UuidSerializer::class)
    public val id: UUID = UUID.randomUUID(),
    public val kind: Kind,
    public val filename: String,
    public val mimeType: String,
    /** Inline bytes. Either [data] or [url] is set. */
    @Serializable(with = Base64ByteArraySerializer::class)
    public val data: ByteArray? = null,
    public val url: String? = null,
) {
    @Serializable
    public enum class Kind {
        @SerialName("image") Image,
        @SerialName("file") File,
        @SerialName("audio") Audio,
    }

    public val byteCount: Int?
        get() = data?.size

    /** `data:` URL for inline transmission to providers. */
    public val dataUrl: String?
        get() = data?.let { "data:$mimeType;base64,${Base64.getEncoder().encodeToString(it)}" }

    public fun copy(
        id: UUID = this.id,
        kind: Kind = this.kind,
        filename: String = this.filename,
        mimeType: String = this.mimeType,
        data: ByteArray? = this.data,
        url: String? = this.url,
    ): ChatAttachment = ChatAttachment(id, kind, filename, mimeType, data, url)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChatAttachment) return false
        return id == other.id && kind == other.kind && filename == other.filename && mimeType == other.mimeType &&
            url == other.url && (data?.contentEquals(other.data) ?: (other.data == null))
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + filename.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + (data?.contentHashCode() ?: 0)
        result = 31 * result + (url?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "ChatAttachment(id=$id, kind=$kind, filename=$filename, mimeType=$mimeType, bytes=${data?.size}, url=$url)"
}

@Serializable
public data class TokenUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val cachedInputTokens: Int = 0,
) {
    public val totalTokens: Int
        get() = inputTokens + outputTokens

    public operator fun plus(other: TokenUsage): TokenUsage = TokenUsage(
        inputTokens = inputTokens + other.inputTokens,
        outputTokens = outputTokens + other.outputTokens,
        reasoningTokens = reasoningTokens + other.reasoningTokens,
        cachedInputTokens = cachedInputTokens + other.cachedInputTokens,
    )
}

/** Why a response ended. Unrecognized raw values decode as [Unknown] instead of failing. */
@Serializable(with = FinishReasonSerializer::class)
public enum class FinishReason(public val rawValue: String) {
    Stop("stop"),
    Length("length"),
    ToolCalls("tool_calls"),
    ContentFilter("content_filter"),
    Cancelled("cancelled"),
    Error("error"),
    Unknown("unknown");

    public companion object {
        public fun fromRawValue(raw: String): FinishReason = entries.firstOrNull { it.rawValue == raw } ?: Unknown

        /** Maps the many provider spellings onto the canonical cases. */
        public fun fromProvider(value: String?): FinishReason = when (value?.lowercase()) {
            "stop", "end_turn", "stop_sequence", "completed", "finish_reason_stop", "eos" -> Stop
            "length", "max_tokens", "max_output_tokens", "incomplete" -> Length
            "tool_calls", "tool_use", "function_call" -> ToolCalls
            "content_filter", "safety", "refusal", "recitation" -> ContentFilter
            "cancelled", "canceled" -> Cancelled
            "error", "failed" -> Error
            null -> Stop
            else -> Unknown
        }
    }
}

internal object FinishReasonSerializer : KSerializer<FinishReason> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.openchatui.models.FinishReason", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: FinishReason) {
        encoder.encodeString(value.rawValue)
    }

    override fun deserialize(decoder: Decoder): FinishReason = FinishReason.fromRawValue(decoder.decodeString())
}

@Serializable
public enum class ReasoningEffort(public val rawValue: String) {
    @SerialName("none") None("none"),
    @SerialName("minimal") Minimal("minimal"),
    @SerialName("low") Low("low"),
    @SerialName("medium") Medium("medium"),
    @SerialName("high") High("high"),
    @SerialName("xhigh") XHigh("xhigh"),
    @SerialName("max") Max("max");

    public val displayName: String
        get() = when (this) {
            None -> "Off"
            Minimal -> "Minimal"
            Low -> "Low"
            Medium -> "Medium"
            High -> "High"
            XHigh -> "Extra"
            Max -> "Max"
        }
}

@Serializable
public data class ModelDescriptor(
    val id: String,
    val displayName: String,
    val summary: String? = null,
    val supportsReasoning: Boolean = false,
    val supportsTools: Boolean = true,
    val supportsImages: Boolean = false,
    val supportsFiles: Boolean = false,
    val contextWindow: Int? = null,
    val defaultReasoningEffort: ReasoningEffort? = null,
    /** Listed first in the model picker. Other models sit under "More models". */
    val isFeatured: Boolean = true,
    /** A short note under the name, such as when the model is going away. */
    val notice: String? = null,
    /** The effort levels this model accepts, lowest first. */
    val reasoningEfforts: List<ReasoningEffort> = listOf(ReasoningEffort.Low, ReasoningEffort.Medium, ReasoningEffort.High),
    /** Short cautions shown beside a level in the picker, such as "4× or more usage" for Max. */
    val effortWarnings: Map<ReasoningEffort, String> = emptyMap(),
) {
    /**
     * The effort a new chat starts at: the model's default, else Medium, else its lowest level.
     * `null` for models that don't reason.
     */
    public val startingEffort: ReasoningEffort?
        get() {
            if (!supportsReasoning) return null
            defaultReasoningEffort?.let { return it }
            return if (ReasoningEffort.Medium in reasoningEfforts) ReasoningEffort.Medium else reasoningEfforts.firstOrNull()
        }
}

@Serializable
public data class ChatSkill(
    val id: String,
    val name: String,
    val summary: String,
    /** Instructions appended to the system prompt while the skill is enabled. */
    val instructions: String,
    val isEnabled: Boolean = false,
)

@Serializable
public data class ConnectorToolPolicy(
    val toolName: String,
    val displayName: String,
    val policy: ApprovalPolicy,
) {
    public val id: String
        get() = toolName
}

@Serializable
public data class ConnectorDescriptor(
    val id: String,
    val displayName: String,
    val summary: String,
    /** Icon name for the connector row. iOS stores an SF Symbol name here. */
    val systemImage: String,
    val kind: Kind,
    val isEnabled: Boolean = false,
    @SerialName("serverURL")
    val serverUrl: String? = null,
    val toolPolicies: List<ConnectorToolPolicy> = emptyList(),
) {
    @Serializable
    public enum class Kind {
        @SerialName("builtIn") BuiltIn,

        /** A capability backed by an OS framework (EventKit/HealthKit on iOS, platform providers on Android). */
        @SerialName("appleFramework") PlatformFramework,
        @SerialName("remoteMCP") RemoteMcp,
    }

    public fun policy(forTool: String): ApprovalPolicy? = toolPolicies.firstOrNull { it.toolName == forTool }?.policy
}
