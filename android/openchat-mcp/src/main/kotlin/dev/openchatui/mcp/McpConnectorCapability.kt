package dev.openchatui.mcp

import dev.openchatui.core.CapabilityContext
import dev.openchatui.core.CapabilityResult
import dev.openchatui.core.ChatCapability
import dev.openchatui.core.failure
import dev.openchatui.models.boolValue
import dev.openchatui.models.get
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.ConnectorDescriptor
import dev.openchatui.models.ConnectorToolPolicy
import dev.openchatui.models.JsonSchemaValue
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.PayloadCoding
import dev.openchatui.models.parseJsonValue
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonObject

/**
 * Exposes a remote MCP server's tools to the model, with an `Always / Ask / Never` policy per tool.
 *
 * Tool names are namespaced as `<serverId>__<toolName>` so two servers can't collide. Tools with an
 * MCP Apps UI resource also return an inline sandboxed app card.
 */
public class McpConnectorCapability(
    public val serverId: String,
    public val serverName: String,
    public val client: McpClient,
    public val remoteTools: List<McpTool>,
    policies: Map<String, ApprovalPolicy> = emptyMap(),
) : ChatCapability {
    /** Policies keyed by namespaced tool name. Missing tools ask. */
    public var toolPolicies: Map<String, ApprovalPolicy> = policies
        private set

    override val id: String
        get() = "mcp.$serverId"
    override val displayName: String
        get() = serverName
    override val systemImage: String = "server.rack"
    override val defaultApprovalPolicy: ApprovalPolicy = ApprovalPolicy.Ask

    override val tools: List<ChatToolDefinition>
        get() = remoteTools.map { tool ->
            ChatToolDefinition(
                name = namespacedName(serverId, tool.name),
                description = tool.description ?: tool.displayTitle,
                parameters = JsonSchemaValue.Raw(tool.inputSchema),
                isReadOnly = tool.annotations?.get("readOnlyHint")?.boolValue ?: false,
            )
        }

    public fun policy(toolName: String): ApprovalPolicy = toolPolicies[toolName] ?: defaultApprovalPolicy

    public fun setPolicy(policy: ApprovalPolicy, toolName: String) {
        toolPolicies = toolPolicies + (toolName to policy)
    }

    /** For the Connectors sheet. Tool policies feed `ChatPreferences.applyPolicies`. */
    public val connectorDescriptor: ConnectorDescriptor
        get() = ConnectorDescriptor(
            id = id,
            displayName = serverName,
            summary = "Tools from $serverName",
            systemImage = systemImage,
            kind = ConnectorDescriptor.Kind.RemoteMcp,
            isEnabled = true,
            serverUrl = client.serverUrl,
            toolPolicies = remoteTools.map { tool ->
                val name = namespacedName(serverId, tool.name)
                ConnectorToolPolicy(name, tool.displayTitle, policy(name))
            },
        )

    override fun approvalSummary(toolName: String, argumentsJson: String): String? =
        remoteTool(toolName)?.let { "Use \"${it.displayTitle}\" on $serverName" }

    override fun toolTitle(toolName: String): String? = remoteTool(toolName)?.displayTitle

    override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult {
        val tool = remoteTool(toolName) ?: return CapabilityResult.failure("This tool isn't available from $serverName anymore.")
        if (policy(toolName) == ApprovalPolicy.Never) return CapabilityResult.failure("This tool is turned off for $serverName.")
        val trimmed = argumentsJson.trim()
        val arguments = if (trimmed.isEmpty()) JsonObject(emptyMap()) else parseJsonValue(trimmed) ?: JsonObject(emptyMap())
        val result = try {
            client.callTool(tool.name, arguments)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.error("MCP tool ${tool.name} on $serverId failed: ${ChatError.wrap(error).diagnosticMessage}")
            return CapabilityResult.failure("$serverName couldn't complete this request. Try again later.")
        }
        val artifacts = mutableListOf<ArtifactItem>()
        val uri = tool.uiResourceUri
        if (!result.isError && uri != null) {
            try {
                val html = client.readResource(uri).firstOrNull { it.isHtml || it.mimeType == null }?.textValue
                if (html != null) artifacts.add(makeAppArtifact(tool.displayTitle, html))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.error("MCP app resource for ${tool.name} failed to load: ${ChatError.wrap(error).diagnosticMessage}")
            }
        }
        val output = result.textOutput.ifEmpty { if (result.isError) "The tool reported an error." else "Done." }
        return CapabilityResult(output, artifacts, result.isError)
    }

    internal fun remoteTool(namespaced: String): McpTool? = remoteTools.firstOrNull { namespacedName(serverId, it.name) == namespaced }

    internal fun makeAppArtifact(title: String, html: String): ArtifactItem = ArtifactItem(
        kind = ArtifactKind.InlineWidget,
        title = title,
        mimeType = "text/html",
        storage = ArtifactStorage.Inline(html),
        capabilityId = APP_CAPABILITY_ID,
        payload = PayloadCoding.encode(McpAppPayload(title, html, serverId, serverName)),
    )

    public companion object {
        /** Artifacts carrying MCP App HTML. Rendered by `registerMcpApps()`. */
        public const val APP_CAPABILITY_ID: String = "mcp.app"
        internal const val MAXIMUM_TOOL_NAME_LENGTH = 64
        private val log = OpenChatLog("MCP.Connector")

        /** Initializes the session and discovers the server's tools. */
        public suspend fun connect(serverId: String, displayName: String, client: McpClient, policies: Map<String, ApprovalPolicy> = emptyMap()): McpConnectorCapability =
            McpConnectorCapability(serverId, displayName, client, client.listTools(), policies)

        /** `<serverId>__<toolName>` with anything outside `[a-zA-Z0-9_-]` replaced by `_`, at most 64 characters. */
        public fun namespacedName(serverId: String, toolName: String): String =
            (sanitize(serverId) + "__" + sanitize(toolName)).take(MAXIMUM_TOOL_NAME_LENGTH)

        internal fun sanitize(text: String): String = buildString {
            // One replacement per character the person sees, so "é" becomes a single underscore.
            var index = 0
            while (index < text.length) {
                val codePoint = text.codePointAt(index)
                val allowed = codePoint < 0x80 && (Character.isLetterOrDigit(codePoint) || codePoint == '_'.code || codePoint == '-'.code)
                append(if (allowed) codePoint.toChar() else '_')
                index += Character.charCount(codePoint)
            }
        }
    }
}
