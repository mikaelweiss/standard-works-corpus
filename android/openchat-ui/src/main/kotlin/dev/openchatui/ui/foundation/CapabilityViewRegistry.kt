package dev.openchatui.ui.foundation

import dev.openchatui.models.ChatConversation
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.CapabilityId
import dev.openchatui.models.ChatTheme
import dev.openchatui.models.JsonValue
import dev.openchatui.models.OpenChatBrandConfig
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.decodePayload
import java.util.UUID
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.serializer

/** Who can open a shared chat's link. */
public enum class OpenChatShareAccess {
    OnlyMe,
    AnyoneWithLink,
}

/**
 * Publishes chats and artifacts as links on the host app's own servers. OpenChatUI only draws the
 * Share sheets; without a provider it falls back to the system share sheet with the content itself.
 */
public interface OpenChatSharingProvider {
    /** The access choices the Share sheet offers. One choice hides the picker. */
    public val supportedAccess: List<OpenChatShareAccess> get() = OpenChatShareAccess.entries

    /** Who can open the chat's link now, [OpenChatShareAccess.OnlyMe] when it has none. */
    public suspend fun currentAccess(conversationId: UUID): OpenChatShareAccess = OpenChatShareAccess.OnlyMe

    /**
     * Sets who can open the chat's link. [OpenChatShareAccess.AnyoneWithLink] returns a link to the chat
     * as it stands now, without later messages; [OpenChatShareAccess.OnlyMe] turns any existing link
     * off and returns `null`.
     */
    public suspend fun setAccess(access: OpenChatShareAccess, conversation: ChatConversation): String?

    /** A link to the artifact's latest version. */
    public suspend fun shareLink(artifact: ArtifactItem, conversationId: UUID): String
}

/** Something a capability view can hand to the system share sheet. */
public sealed interface CapabilityShareItem {
    public data class Text(val text: String) : CapabilityShareItem

    public data class Url(val url: String) : CapabilityShareItem
}

/** What a capability view can ask the chat to do. Supplied by `ChatView` to every registered renderer. */
public interface CapabilityViewContext {
    public val conversationId: UUID
    public val isIncognito: Boolean
    public val theme: ChatTheme
    public val brand: OpenChatBrandConfig

    /** Sends [text] as a new user message, as if the person typed it. */
    public fun sendFollowUp(text: String)

    /** Presents [content] in a themed sheet with a close button and centered title. */
    public fun presentSheet(title: String, content: @Composable () -> Unit)

    /** Opens an artifact full screen with the registered artifact viewer. */
    public fun openArtifact(artifact: ArtifactItem)

    public fun copyToClipboard(text: String)

    /** Whether [artifactShareLink] can make links, so the share sheet offers them. */
    public val sharesLinks: Boolean get() = false

    /** Saves a new title for an artifact in this conversation. */
    public fun renameArtifact(artifactId: String, title: String) {}

    /** A link to [artifact] that always shows its latest version, or `null` when the app has no sharing service. */
    public suspend fun artifactShareLink(artifact: ArtifactItem): String? = null

    public fun share(item: CapabilityShareItem)

    /** Stores small per-card UI state (quiz answers, servings) for this conversation. */
    public fun persistCardState(state: JsonValue, key: String)

    public fun loadCardState(key: String): JsonValue?
}

public typealias ToolResultViewRenderer = @Composable (ToolResultItem, CapabilityViewContext) -> Unit
public typealias ArtifactViewRenderer = @Composable (ArtifactItem, CapabilityViewContext) -> Unit
public typealias FullScreenArtifactRenderer = @Composable (ArtifactItem, CapabilityViewContext, dismiss: () -> Unit) -> Unit

/** Inline math as styled text, so it flows inside a paragraph. */
public typealias InlineMathRenderer = (latex: String, theme: ChatTheme) -> AnnotatedString
public typealias DisplayMathRenderer = @Composable (latex: String, theme: ChatTheme) -> Unit
public typealias LiveVoiceRenderer = @Composable (CapabilityViewContext, dismiss: () -> Unit) -> Unit

/**
 * Dictation and Read Aloud as the composer and action bar need them.
 *
 * Back the properties with Compose snapshot state (`mutableStateOf`) so the mic and Read Aloud
 * buttons update as they change.
 */
public interface VoiceInteractionProvider {
    public val isRecording: Boolean
    public val isSpeaking: Boolean

    /** The message being read aloud, if any. */
    public val speakingMessageId: String?

    public suspend fun startRecording()

    /** Stops recording and returns the transcript, or `null` if nothing usable was heard. */
    public suspend fun stopRecordingAndTranscribe(): String?

    public fun cancelRecording()

    public suspend fun readAloud(text: String, messageId: String?)

    public fun stopSpeaking()

    /** Microphone loudness from 0 to 1 while recording, for the level meter and voice mode. */
    public val inputLevel: Double get() = 0.0
}

/** Renderers for the artifact kinds an artifacts module provides. `:openchat-ui` never links a web view; it only calls these. */
public data class ArtifactRendererSet(
    val inlineWidget: ArtifactViewRenderer? = null,
    val artifactPreview: ArtifactViewRenderer? = null,
    val fullScreen: FullScreenArtifactRenderer? = null,
    val fileCard: ArtifactViewRenderer? = null,
)

public data class MathRendererSet(
    /** `null` keeps the monospace fallback inline. */
    val inline: InlineMathRenderer?,
    val display: DisplayMathRenderer,
)

/**
 * Where opt-in modules plug their composables into the chat without `:openchat-ui` depending on them.
 *
 * Register everything before the first `ChatView` appears. Lookups fall back to plain summary
 * cards, so an unregistered capability never renders as a blank or broken view.
 */
public class CapabilityViewRegistry {
    private val toolResultRenderers = mutableMapOf<String, ToolResultViewRenderer>()
    private val artifactRenderersByCapability = mutableMapOf<String, ArtifactViewRenderer>()

    public var artifactRenderers: ArtifactRendererSet = ArtifactRendererSet()
        private set
    public var mathRenderers: MathRendererSet? = null
        private set
    public var voice: VoiceInteractionProvider? = null
        private set
    public var liveVoice: LiveVoiceRenderer? = null
        private set

    // Registration

    /** Renders the result of a tool owned by [capabilityId] inline in the thread. */
    public fun register(capabilityId: String, renderer: ToolResultViewRenderer) {
        toolResultRenderers[capabilityId] = renderer
    }

    /** Renders artifacts whose `capabilityId` matches, for example `CapabilityId.WEATHER` cards. */
    public fun registerArtifactView(capabilityId: String, renderer: ArtifactViewRenderer) {
        artifactRenderersByCapability[capabilityId] = renderer
    }

    /** Called by an artifacts module to provide widget, artifact, and file views. `null` keeps any earlier renderer. */
    public fun registerArtifactRenderer(
        inlineWidget: ArtifactViewRenderer? = null,
        artifactPreview: ArtifactViewRenderer? = null,
        fullScreen: FullScreenArtifactRenderer? = null,
        fileCard: ArtifactViewRenderer? = null,
    ) {
        artifactRenderers = ArtifactRendererSet(
            inlineWidget = inlineWidget ?: artifactRenderers.inlineWidget,
            artifactPreview = artifactPreview ?: artifactRenderers.artifactPreview,
            fullScreen = fullScreen ?: artifactRenderers.fullScreen,
            fileCard = fileCard ?: artifactRenderers.fileCard,
        )
    }

    /** Called by a math module. Without it, math shows as monospace source text. */
    public fun registerMathRenderer(inline: InlineMathRenderer? = null, display: DisplayMathRenderer) {
        mathRenderers = MathRendererSet(inline, display)
    }

    /** Plugs in dictation and Read Aloud, plus an optional full-screen live voice mode. */
    public fun registerVoiceHandlers(provider: VoiceInteractionProvider, liveVoice: LiveVoiceRenderer? = null) {
        voice = provider
        this.liveVoice = liveVoice
    }

    // Lookup

    public fun hasToolResultRenderer(capabilityId: String): Boolean = capabilityId in toolResultRenderers

    public fun toolResultRenderer(capabilityId: String): ToolResultViewRenderer? = toolResultRenderers[capabilityId]

    /**
     * The registered renderer for an artifact, or `null` when the caller should show a fallback card.
     *
     * Kind-based renderers only receive artifacts that belong to the artifacts capability, so a card
     * payload is never handed to the web widget renderer by mistake.
     */
    public fun artifactRenderer(artifact: ArtifactItem): ArtifactViewRenderer? {
        val capabilityId = artifact.capabilityId
        if (capabilityId != null) artifactRenderersByCapability[capabilityId]?.let { return it }
        if (!isArtifactsCapability(capabilityId)) return null
        return when (artifact.kind) {
            ArtifactKind.InlineWidget -> artifactRenderers.inlineWidget
            ArtifactKind.Artifact -> artifactRenderers.artifactPreview
            ArtifactKind.File -> artifactRenderers.fileCard
        }
    }

    public val fullScreenArtifactRenderer: FullScreenArtifactRenderer?
        get() = artifactRenderers.fullScreen

    /**
     * Registers a card renderer that decodes the artifact's payload with [deserializer].
     * Payloads that fail to decode show a plain "can't be shown" card and log the details.
     */
    public fun <Payload> registerCard(
        capabilityId: String,
        deserializer: DeserializationStrategy<Payload>,
        content: @Composable (Payload, ArtifactItem, CapabilityViewContext) -> Unit,
    ) {
        registerArtifactView(capabilityId) { artifact, context ->
            val decoded = try {
                artifact.decodePayload(deserializer)
            } catch (error: Exception) {
                log.error("Card payload for $capabilityId failed to decode: $error")
                null
            }
            if (decoded == null) CapabilityUnavailableCard(title = artifact.title) else content(decoded, artifact, context)
        }
    }

    public inline fun <reified Payload> registerCard(
        capabilityId: String,
        noinline content: @Composable (Payload, ArtifactItem, CapabilityViewContext) -> Unit,
    ) {
        registerCard(capabilityId, serializer<Payload>(), content)
    }

    public companion object {
        private val log = OpenChatLog("UI.Cards")

        internal fun isArtifactsCapability(capabilityId: String?): Boolean =
            capabilityId == null || capabilityId in setOf(CapabilityId.INTERACTIVE_WIDGET, CapabilityId.ARTIFACT, CapabilityId.FILE)
    }
}
