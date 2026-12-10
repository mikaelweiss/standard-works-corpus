package dev.openchatui.ui.sheets

import dev.openchatui.ui.foundation.OpenChatClipboard
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.ConnectorAccess
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ChatError
import dev.openchatui.models.ConnectorDescriptor
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.foundation.DisclosureChevron
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.SegmentedPicker
import dev.openchatui.ui.foundation.SelectionCheckmark
import dev.openchatui.ui.foundation.SheetPrimaryButton
import dev.openchatui.ui.foundation.SheetRow
import dev.openchatui.ui.foundation.SheetScaffold
import dev.openchatui.ui.foundation.SheetSection
import dev.openchatui.ui.foundation.SheetTextInput
import dev.openchatui.ui.foundation.ThemedSwitch
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.destructiveColor
import dev.openchatui.ui.foundation.mutedTextColor
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

public object ConnectorPolicyText {
    public fun label(policy: ApprovalPolicy): String = when (policy) {
        ApprovalPolicy.Never -> "Never"
        ApprovalPolicy.Ask -> "Ask each time"
        ApprovalPolicy.AlwaysAllow -> "Always"
    }

    public fun shortLabel(policy: ApprovalPolicy): String = when (policy) {
        ApprovalPolicy.Never -> "Never"
        ApprovalPolicy.Ask -> "Ask"
        ApprovalPolicy.AlwaysAllow -> "Always"
    }

    /** Tool-level wording: "Blocked", "Needs approval", "Always allow". */
    public fun toolTitle(policy: ApprovalPolicy): String = when (policy) {
        ApprovalPolicy.Never -> "Blocked"
        ApprovalPolicy.Ask -> "Needs approval"
        ApprovalPolicy.AlwaysAllow -> "Always allow"
    }

    public fun toolValue(policy: ApprovalPolicy): String = when (policy) {
        ApprovalPolicy.Never -> "Blocked"
        ApprovalPolicy.Ask -> "Ask"
        ApprovalPolicy.AlwaysAllow -> "Always"
    }

    public fun toolSummary(policy: ApprovalPolicy, assistantName: String): String = when (policy) {
        ApprovalPolicy.Never -> "$assistantName can't use this tool."
        ApprovalPolicy.Ask -> "$assistantName asks before each use."
        ApprovalPolicy.AlwaysAllow -> "$assistantName uses this tool without asking."
    }

    /** The person's choice for one kind of tool, else the matching capability's default, else Ask. */
    public fun currentPolicy(connector: ConnectorDescriptor, readOnly: Boolean, configuration: OpenChatConfiguration): ApprovalPolicy {
        val access = configuration.preferences.access(connector.id)
        return (if (readOnly) access?.read else access?.write)
            ?: configuration.capabilities.firstOrNull { it.id == connector.id }?.defaultApprovalPolicy
            ?: ApprovalPolicy.Ask
    }

    /** Whether the connector has tools that only read, and tools that change or send data. */
    public fun toolKinds(connector: ConnectorDescriptor, configuration: OpenChatConfiguration): Pair<Boolean, Boolean> {
        val tools = configuration.capabilities.firstOrNull { it.id == connector.id }?.tools.orEmpty()
        if (tools.isEmpty()) return true to true
        return tools.any { it.isReadOnly } to tools.any { !it.isReadOnly }
    }

    /** "Read and write", "Read only", "Write only", or "Never" for the Connectors list. */
    public fun accessSummary(connector: ConnectorDescriptor, configuration: OpenChatConfiguration): String {
        val (reads, writes) = toolKinds(connector, configuration)
        val canRead = reads && currentPolicy(connector, readOnly = true, configuration) != ApprovalPolicy.Never
        val canWrite = writes && currentPolicy(connector, readOnly = false, configuration) != ApprovalPolicy.Never
        return when {
            canRead && canWrite -> "Read and write"
            canRead -> if (writes) "Read only" else "Read"
            canWrite -> if (reads) "Write only" else "Write"
            else -> "Never"
        }
    }

    /** The shared policy of every tool on a remote server, or "Custom" when they differ. */
    public fun allToolsValue(connector: ConnectorDescriptor): String {
        val policies = connector.toolPolicies.map { it.policy }.toSet()
        return policies.singleOrNull()?.let(::toolValue) ?: "Custom"
    }

    /** An `https` URL with a host, or `null`. Custom connectors only accept HTTPS servers. */
    public fun validatedServerUrl(address: String): String? {
        val trimmed = address.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrEmpty()) return null
        return trimmed
    }
}

private sealed interface ConnectorsPage {
    data object List : ConnectorsPage
    data class Detail(val connectorId: String) : ConnectorsPage
    /** One remote tool's policy, or every tool's when [toolName] is `null`. */
    data class ToolPolicy(val connectorId: String, val toolName: String?) : ConnectorsPage
    data object AddCustom : ConnectorsPage
}

/** "Connectors" sheet: discovery, on-device connectors, remote MCP servers, and Add custom connector. */
@Composable
public fun ConnectorsSheet(session: ChatSession, configuration: OpenChatConfiguration, onClose: () -> Unit) {
    var page: ConnectorsPage by remember { mutableStateOf(ConnectorsPage.List) }
    when (val current = page) {
        ConnectorsPage.List -> ConnectorList(configuration, onClose, onOpen = { page = ConnectorsPage.Detail(it) }, onAdd = { page = ConnectorsPage.AddCustom })
        is ConnectorsPage.Detail -> ConnectorDetailView(
            current.connectorId,
            session,
            configuration,
            onBack = { page = ConnectorsPage.List },
            onOpenTool = { toolName -> page = ConnectorsPage.ToolPolicy(current.connectorId, toolName) },
        )
        is ConnectorsPage.ToolPolicy -> ToolPolicyPage(current.connectorId, current.toolName, session, configuration) {
            page = ConnectorsPage.Detail(current.connectorId)
        }
        ConnectorsPage.AddCustom -> AddCustomConnectorSheet(configuration, onClose = { page = ConnectorsPage.List })
    }
}

@Composable
private fun ConnectorList(configuration: OpenChatConfiguration, onClose: () -> Unit, onOpen: (String) -> Unit, onAdd: () -> Unit) {
    val preferences = configuration.preferences
    fun connectors(kind: ConnectorDescriptor.Kind) = preferences.connectors.filter { it.kind == kind }
    SheetScaffold("Connectors", onClose) {
        SheetSection(
            footer = if (configuration.features.connectorDiscovery) {
                "Suggests connectors that could help with a request."
            } else {
                "Connector discovery isn't available in this app."
            },
        ) {
            SheetRow(title = "Connector discovery", icon = OpenChatIcons.Search) {
                ThemedSwitch(
                    preferences.isConnectorDiscoveryEnabled,
                    { preferences.isConnectorDiscoveryEnabled = it },
                    "Connector discovery",
                    enabled = configuration.features.connectorDiscovery,
                )
            }
        }
        ConnectorSection("On this device", connectors(ConnectorDescriptor.Kind.PlatformFramework), configuration, "No on-device connectors are set up in this app.", onOpen)
        if (connectors(ConnectorDescriptor.Kind.BuiltIn).isNotEmpty()) {
            ConnectorSection("Built in", connectors(ConnectorDescriptor.Kind.BuiltIn), configuration, null, onOpen)
        }
        ConnectorSection("Remote servers", connectors(ConnectorDescriptor.Kind.RemoteMcp), configuration, "No remote servers added yet.", onOpen)
        val canAdd = configuration.onAddCustomConnector != null
        SheetSection(footer = if (canAdd) null else "Custom connectors aren't available in this app.") {
            SheetRow(title = "Add custom connector", icon = OpenChatIcons.Add, enabled = canAdd, onClick = onAdd)
        }
    }
}

@Composable
private fun ConnectorSection(
    title: String,
    connectors: List<ConnectorDescriptor>,
    configuration: OpenChatConfiguration,
    emptyText: String?,
    onOpen: (String) -> Unit,
) {
    if (connectors.isEmpty()) {
        if (emptyText != null) SheetSection(title = title) { SheetRow(title = emptyText) }
        return
    }
    SheetSection(title = title) {
        connectors.forEachIndexed { index, connector ->
            val subtitle = when (connector.kind) {
                ConnectorDescriptor.Kind.RemoteMcp -> connector.toolPolicies.size.let { if (it == 1) "1 tool" else "$it tools" }
                else -> ConnectorPolicyText.accessSummary(connector, configuration)
            }
            SheetRow(
                title = connector.displayName,
                icon = OpenChatIcons.named(connector.systemImage),
                subtitle = subtitle,
                onClick = { onOpen(connector.id) },
            ) { DisclosureChevron() }
        }
    }
}

/**
 * One connector. On-device and built-in connectors get read and write access choices. Remote
 * servers show their address, then "All tools" and each tool, which open a policy page.
 */
@Composable
public fun ConnectorDetailView(
    connectorId: String,
    session: ChatSession,
    configuration: OpenChatConfiguration,
    onBack: () -> Unit,
    onOpenTool: (String?) -> Unit = {},
) {
    val context = LocalContext.current
    var didCopyUrl by remember { mutableStateOf(false) }
    val connector = configuration.preferences.connectors.firstOrNull { it.id == connectorId }
    SheetScaffold(connector?.displayName ?: "Connector", onBack, isPushed = true) {
        if (connector == null) {
            SheetSection { SheetRow(title = "This connector was removed.") }
            return@SheetScaffold
        }
        when (connector.kind) {
            ConnectorDescriptor.Kind.BuiltIn, ConnectorDescriptor.Kind.PlatformFramework -> {
                val (reads, writes) = ConnectorPolicyText.toolKinds(connector, configuration)
                if (reads) AccessSection(connector, readOnly = true, "Allow read access", if (writes) null else connector.summary, session, configuration)
                if (writes) AccessSection(connector, readOnly = false, "Allow write access", connector.summary, session, configuration)
            }
            ConnectorDescriptor.Kind.RemoteMcp -> {
                connector.serverUrl?.let { url ->
                    SheetSection(footer = connector.summary.ifEmpty { null }) {
                        SheetRow(title = "Connector URL", subtitle = url) {
                            IconButton(onClick = {
                                OpenChatClipboard.copy(context, url)
                                didCopyUrl = true
                            }) { Icon(if (didCopyUrl) OpenChatIcons.Check else OpenChatIcons.Copy, contentDescription = if (didCopyUrl) "Copied" else "Copy address") }
                        }
                    }
                }
                if (connector.toolPolicies.isEmpty()) {
                    SheetSection { SheetRow(title = "This server hasn't listed any tools.") }
                } else {
                    SheetSection {
                        SheetRow(title = "All tools", onClick = { onOpenTool(null) }) { PolicyValue(ConnectorPolicyText.allToolsValue(connector)) }
                    }
                    SheetSection(title = "Tools") {
                        for (tool in connector.toolPolicies) {
                            SheetRow(title = tool.displayName, icon = OpenChatIcons.named(connector.systemImage), onClick = { onOpenTool(tool.toolName) }) {
                                PolicyValue(ConnectorPolicyText.toolValue(connector.policy(tool.toolName) ?: tool.policy))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccessSection(
    connector: ConnectorDescriptor,
    readOnly: Boolean,
    title: String,
    footer: String?,
    session: ChatSession,
    configuration: OpenChatConfiguration,
) {
    val current = ConnectorPolicyText.currentPolicy(connector, readOnly, configuration)
    SheetSection(title = title, footer = footer?.ifEmpty { null }) {
        for (policy in listOf(ApprovalPolicy.Never, ApprovalPolicy.Ask, ApprovalPolicy.AlwaysAllow)) {
            SheetRow(title = ConnectorPolicyText.label(policy), onClick = {
                val access = configuration.preferences.access(connector.id) ?: ConnectorAccess()
                configuration.preferences.setAccess(if (readOnly) access.copy(read = policy) else access.copy(write = policy), connector.id)
                session.capabilities = configuration.makeCapabilityRegistry()
            }) { SelectionCheckmark(policy == current) }
        }
    }
}

@Composable
private fun PolicyValue(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Blocked, Needs approval, or Always allow for one remote tool or all of them. Picking one goes back. */
@Composable
private fun ToolPolicyPage(connectorId: String, toolName: String?, session: ChatSession, configuration: OpenChatConfiguration, onBack: () -> Unit) {
    val brand = LocalChatBrand.current
    val connector = configuration.preferences.connectors.firstOrNull { it.id == connectorId }
    val tools = connector?.toolPolicies.orEmpty().filter { toolName == null || it.toolName == toolName }
    val title = if (toolName == null) "All tools" else tools.firstOrNull()?.displayName ?: "Tool"
    val current = tools.map { connector?.policy(it.toolName) ?: it.policy }.toSet().singleOrNull()
    SheetScaffold(title, onBack, isPushed = true) {
        SheetSection {
            for (policy in listOf(ApprovalPolicy.Never, ApprovalPolicy.Ask, ApprovalPolicy.AlwaysAllow)) {
                SheetRow(
                    title = ConnectorPolicyText.toolTitle(policy),
                    subtitle = ConnectorPolicyText.toolSummary(policy, brand.assistantName),
                    onClick = {
                        for (tool in tools) configuration.preferences.setToolPolicy(policy, connectorId, tool.toolName)
                        session.capabilities = configuration.makeCapabilityRegistry()
                        onBack()
                    },
                ) { SelectionCheckmark(policy == current) }
            }
        }
    }
}

/** Registers a remote MCP server through the host's handler. */
@Composable
public fun AddCustomConnectorSheet(configuration: OpenChatConfiguration, onClose: () -> Unit) {
    val theme = LocalChatTheme.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    var isAdding by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val url = ConnectorPolicyText.validatedServerUrl(address)
    val canAdd = name.isNotBlank() && url != null && !isAdding
    SheetScaffold("Add custom connector", onClose, isPushed = true) {
        SheetTextInput("Name", "Team wiki", name, { name = it })
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetTextInput("Server address", "https://example.com/mcp", address, { address = it }, keyboardType = KeyboardType.Uri)
            Text("Only HTTPS addresses are supported.", style = theme.captionStyle.copy(color = theme.mutedTextColor), modifier = Modifier.padding(horizontal = 4.dp))
        }
        errorText?.let { Text(it, style = theme.captionStyle.copy(color = theme.destructiveColor), modifier = Modifier.padding(horizontal = 4.dp)) }
        SheetPrimaryButton(if (isAdding) "Adding..." else "Add", enabled = canAdd, onClick = {
            val handler = configuration.onAddCustomConnector ?: return@SheetPrimaryButton
            val serverUrl = url ?: return@SheetPrimaryButton
            isAdding = true
            errorText = null
            scope.launch {
                try {
                    val connector = handler(name.trim(), serverUrl)
                    val preferences = configuration.preferences
                    preferences.connectors = preferences.connectors.filter { it.id != connector.id } + connector
                    isAdding = false
                    onClose()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    log.error("Adding connector failed: ${ChatError.wrap(error).diagnosticMessage}")
                    isAdding = false
                    errorText = "Couldn't add this connector. Check the address and try again."
                }
            }
        })
    }
}

private val log = OpenChatLog("UI.Connectors")
