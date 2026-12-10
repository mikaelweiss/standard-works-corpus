package dev.openchatui.ui.foundation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.openchatui.core.CapabilityRegistry
import dev.openchatui.core.ChatCapability
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionConfiguration
import dev.openchatui.core.ChatWorkspace
import dev.openchatui.core.ConversationStore
import dev.openchatui.core.InMemoryConversationStore
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatSkill
import dev.openchatui.models.ChatTheme
import dev.openchatui.models.ConnectorDescriptor
import dev.openchatui.models.JsonValue
import dev.openchatui.models.ModelDescriptor
import dev.openchatui.models.OpenChatBrandConfig
import dev.openchatui.transports.ChatEndpoint
import dev.openchatui.transports.ChatTransport
import java.util.UUID
import kotlinx.coroutines.CoroutineScope

/**
 * A sample photo for emulator and harness demos. When any are configured, the Photos drawer shows
 * them in a grid instead of the system photo picker, and the camera drawer captures the first one.
 */
public class PreviewPhotoSample(
    public val id: String = UUID.randomUUID().toString(),
    public val title: String,
    public val data: ByteArray,
    public val mimeType: String = "image/jpeg",
) {
    public val attachment: ChatAttachment
        get() {
            val extension = if (mimeType == "image/png") "png" else "jpg"
            return ChatAttachment(kind = ChatAttachment.Kind.Image, filename = "$title.$extension", mimeType = mimeType, data = data)
        }

    override fun equals(other: Any?): Boolean =
        other is PreviewPhotoSample && id == other.id && title == other.title && mimeType == other.mimeType && data.contentEquals(other.data)

    override fun hashCode(): Int = id.hashCode()
}

/** Opt-in controls shown in the chat composer. */
public data class ComposerOptions(
    val plusMenu: Boolean = true,
    val modelPicker: Boolean = true,
    val dictation: Boolean = true,
    val liveVoice: Boolean = true,
) {
    public companion object {
        public val Minimal: ComposerOptions = ComposerOptions(
            plusMenu = false,
            modelPicker = false,
            dictation = false,
            liveVoice = false,
        )
        public val Full: ComposerOptions = ComposerOptions()
    }
}

/** Opt-in actions shown under completed assistant replies. */
public data class MessageActionOptions(
    val copy: Boolean = true,
    val readAloud: Boolean = true,
    val regenerate: Boolean = true,
    val feedback: Boolean = true,
) {
    public val isEmpty: Boolean
        get() = !copy && !readAloud && !regenerate && !feedback

    public companion object {
        public val Full: MessageActionOptions = MessageActionOptions()
    }
}

/**
 * Optional features the host app actually backs. Unsupported features stay visible but disabled,
 * with copy that says so, instead of pretending to work.
 */
public data class OpenChatFeatureSupport(
    val research: Boolean = false,
    val memory: Boolean = false,
    val connectorDiscovery: Boolean = false,
)

/** Files attached to a project. Projects have no file storage of their own, so the host provides it. */
public interface ProjectFileProviding {
    public fun files(projectId: UUID): List<ChatAttachment>

    public suspend fun addFile(attachment: ChatAttachment, projectId: UUID)

    public suspend fun removeFile(id: UUID, projectId: UUID)
}

/** Per-card UI state (quiz answers, recipe servings). Incognito conversations should not persist it. */
public interface CardStateStoring {
    public fun state(key: String, conversationId: UUID): JsonValue?

    public fun setState(state: JsonValue, key: String, conversationId: UUID)
}

/** Keeps card state for the life of the app process. */
public class InMemoryCardStateStore : CardStateStoring {
    private val values = mutableMapOf<String, JsonValue>()

    override fun state(key: String, conversationId: UUID): JsonValue? = synchronized(values) { values["$conversationId/$key"] }

    override fun setState(state: JsonValue, key: String, conversationId: UUID) {
        synchronized(values) { values["$conversationId/$key"] = state }
    }
}

/** Everything [dev.openchatui.ui.conversation.ChatView] and the workspace shell need from the host app. */
public class OpenChatConfiguration(
    public val endpoint: ChatEndpoint,
    /** Overrides the transport built from [endpoint], for example a `MockTransport` in previews. */
    public val transport: ChatTransport? = null,
    public val brand: OpenChatBrandConfig = OpenChatBrandConfig.Default,
    /** Explicit theme. Leave `null` to follow system Light and Dark mode using `brand.lightTheme` and `brand.darkTheme`. */
    public val theme: ChatTheme? = null,
    public val capabilities: List<ChatCapability> = emptyList(),
    public val registry: CapabilityViewRegistry = CapabilityViewRegistry(),
    /** `null` keeps conversations in memory only. */
    public val store: ConversationStore? = null,
    /** Models offered in the model picker. Empty means only `endpoint.model` is shown. */
    public val models: List<ModelDescriptor> = emptyList(),
    public val skills: List<ChatSkill> = emptyList(),
    public val connectors: List<ConnectorDescriptor> = emptyList(),
    /** Sample photos for emulator and harness demos. Leave empty in production. */
    public val previewPhotos: List<PreviewPhotoSample> = emptyList(),
    /** The host app's system prompt. */
    public val baseInstructions: String? = null,
    public val features: OpenChatFeatureSupport = OpenChatFeatureSupport(),
    public val composerOptions: ComposerOptions = ComposerOptions.Full,
    public val messageActions: MessageActionOptions = MessageActionOptions.Full,
    preferences: ChatPreferences? = null,
    public val projectFiles: ProjectFileProviding? = null,
    cardStateStore: CardStateStoring? = null,
    /** Shows the Settings button in the sidebar when set. */
    public val onOpenSettings: (() -> Unit)? = null,
    /** Publishes chats and artifacts as links. `null` shares the content itself through the system share sheet. */
    public val sharing: OpenChatSharingProvider? = null,
    /** Registers a remote MCP server. `null` disables "Add custom connector" with an explanation. */
    public val onAddCustomConnector: (suspend (name: String, url: String) -> ConnectorDescriptor)? = null,
) {
    public val preferences: ChatPreferences = preferences ?: ChatPreferences(connectors)
    public val cardStateStore: CardStateStoring = cardStateStore ?: InMemoryCardStateStore()

    /** The explicit [theme] when set, otherwise `brand.darkTheme` or `brand.lightTheme` for the system mode. */
    public fun resolvedTheme(isSystemInDarkTheme: Boolean): ChatTheme = theme ?: brand.theme(isSystemInDarkTheme)

    /**
     * Resolves the theme while respecting a theme a host pinned around this subtree with
     * [OpenChatThemeOverride]. An inherited adaptive theme still follows the system mode.
     */
    internal fun resolvedTheme(isSystemInDarkTheme: Boolean, inherited: ChatTheme?, isInheritedAdaptive: Boolean): ChatTheme {
        theme?.let { return it }
        if (inherited != null && !isInheritedAdaptive) return inherited
        return brand.theme(isSystemInDarkTheme)
    }

    /** Models shown in the picker, falling back to the endpoint's model. */
    public val availableModels: List<ModelDescriptor>
        get() = models.ifEmpty { listOf(ModelDescriptor(id = endpoint.model, displayName = endpoint.model, supportsReasoning = true)) }

    public val defaultModelId: String
        get() = endpoint.model.ifEmpty { models.firstOrNull()?.id ?: "" }

    public fun model(id: String): ModelDescriptor? = availableModels.firstOrNull { it.id == id }

    public fun makeTransport(): ChatTransport = transport ?: endpoint.makeTransport()

    /** The capability registry with the person's connector and permission choices applied. */
    public fun makeCapabilityRegistry(): CapabilityRegistry {
        val registry = CapabilityRegistry(capabilities)
        preferences.applyPolicies(registry, capabilities)
        return registry
    }

    /**
     * A session for [conversation]. [scope] must run one coroutine at a time, for example
     * `viewModelScope` or a scope on `Dispatchers.Main.immediate`.
     */
    public fun makeSession(scope: CoroutineScope, conversation: ChatConversation = ChatConversation()): ChatSession {
        val modelId = conversation.modelId ?: defaultModelId
        val effort = conversation.reasoningEffort ?: model(modelId)?.startingEffort
        val sessionConfiguration = ChatSessionConfiguration(
            model = modelId,
            baseInstructions = baseInstructions,
            skills = skills,
            reasoningEffort = effort,
            historyMode = endpoint.historyMode,
            backgroundRuns = endpoint.backgroundRuns,
        )
        return ChatSession(
            scope = scope,
            conversation = conversation,
            transport = makeTransport(),
            configuration = sessionConfiguration,
            capabilities = makeCapabilityRegistry(),
            store = store,
        )
    }

    /** A workspace whose sessions come from [makeSession]. [scope] has the same requirements. */
    public fun makeWorkspace(scope: CoroutineScope): ChatWorkspace =
        ChatWorkspace(scope, store ?: InMemoryConversationStore()) { conversation -> makeSession(scope, conversation) }
}

public enum class PermissionMode(public val rawValue: String) {
    /** Each tool follows its own default policy. */
    Auto("auto"),

    /** Every tool that would run on its own asks first. */
    Ask("ask");

    public val displayName: String
        get() = when (this) {
            Auto -> "Auto"
            Ask -> "Ask"
        }
}

/**
 * Choices the person makes in the More and Connectors sheets. Shared by every session in a workspace.
 * Backed by Compose snapshot state, so views that read it update when it changes.
 */
/**
 * What an on-device or built-in connector may do: read data, and change or send it. `null` keeps the
 * capability's default for that kind of tool.
 */
public data class ConnectorAccess(val read: ApprovalPolicy? = null, val write: ApprovalPolicy? = null) {
    public companion object {
        /** The same policy for every tool. */
        public fun all(policy: ApprovalPolicy): ConnectorAccess = ConnectorAccess(policy, policy)
    }
}

public class ChatPreferences(connectors: List<ConnectorDescriptor> = emptyList()) {
    public var isResearchEnabled: Boolean by mutableStateOf(false)
    public var isMemoryEnabled: Boolean by mutableStateOf(false)
    public var isConnectorDiscoveryEnabled: Boolean by mutableStateOf(false)
    public var permissionMode: PermissionMode by mutableStateOf(PermissionMode.Auto)
    public var connectors: List<ConnectorDescriptor> by mutableStateOf(connectors)

    /** Read and write access for built-in and on-device connectors, keyed by connector ID. Missing means the capability's default. */
    public var connectorAccess: Map<String, ConnectorAccess> by mutableStateOf(emptyMap())

    public fun access(connectorId: String): ConnectorAccess? = connectorAccess[connectorId]

    public fun setAccess(access: ConnectorAccess, connectorId: String) {
        connectorAccess = connectorAccess + (connectorId to access)
    }

    public fun setToolPolicy(policy: ApprovalPolicy, connectorId: String, toolName: String) {
        val connector = connectors.firstOrNull { it.id == connectorId } ?: return
        if (connector.toolPolicies.none { it.toolName == toolName }) return
        val updated = connector.copy(
            toolPolicies = connector.toolPolicies.map { if (it.toolName == toolName) it.copy(policy = policy) else it },
        )
        connectors = connectors.map { if (it.id == connectorId) updated else it }
    }

    public fun applyPolicies(registry: CapabilityRegistry, capabilities: List<ChatCapability>) {
        applyPolicies(registry, capabilities, connectors, connectorAccess, permissionMode)
    }

    public companion object {
        /** Connector choices first, then the global permission mode. "Ask" never loosens a `Never` policy. */
        public fun applyPolicies(
            registry: CapabilityRegistry,
            capabilities: List<ChatCapability>,
            connectors: List<ConnectorDescriptor>,
            connectorAccess: Map<String, ConnectorAccess>,
            permissionMode: PermissionMode,
        ) {
            for (connector in connectors) {
                when (connector.kind) {
                    ConnectorDescriptor.Kind.BuiltIn, ConnectorDescriptor.Kind.PlatformFramework -> {
                        val access = connectorAccess[connector.id] ?: continue
                        val capability = capabilities.firstOrNull { it.id == connector.id } ?: continue
                        for (tool in capability.tools) {
                            val policy = if (tool.isReadOnly) access.read else access.write
                            if (policy != null) registry.setPolicy(policy, tool.name)
                        }
                    }
                    ConnectorDescriptor.Kind.RemoteMcp ->
                        for (toolPolicy in connector.toolPolicies) registry.setPolicy(toolPolicy.policy, toolPolicy.toolName)
                }
            }
            if (permissionMode != PermissionMode.Ask) return
            for (capability in capabilities) {
                for (tool in capability.tools) {
                    if (registry.policyForTool(tool.name) == ApprovalPolicy.AlwaysAllow) registry.setPolicy(ApprovalPolicy.Ask, tool.name)
                }
            }
        }
    }
}
