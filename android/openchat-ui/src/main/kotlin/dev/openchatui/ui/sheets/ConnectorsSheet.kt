package dev.openchatui.ui.sheets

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
import dev.openchatui.ui.foundation.SheetDivider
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

    /** The person's choice, else the matching capability's default, else Ask. */
    public fun currentPolicy(connector: ConnectorDescriptor, configuration: OpenChatConfiguration): ApprovalPolicy =
        configuration.preferences.policy(connector.id)
            ?: configuration.capabilities.firstOrNull { it.id == connector.id }?.defaultApprovalPolicy
            ?: ApprovalPolicy.Ask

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
    data object AddCustom : ConnectorsPage
}

/** "Connectors" sheet: discovery, on-device connectors, remote MCP servers, and Add custom connector. */
@Composable
public fun ConnectorsSheet(session: ChatSession, configuration: OpenChatConfiguration, onClose: () -> Unit) {
    var page: ConnectorsPage by remember { mutableStateOf(ConnectorsPage.List) }
    when (val current = page) {
        ConnectorsPage.List -> ConnectorList(configuration, onClose, onOpen = { page = ConnectorsPage.Detail(it) }, onAdd = { page = ConnectorsPage.AddCustom })
        is ConnectorsPage.Detail -> ConnectorDetailView(current.connectorId, session, configuration, onBack = { page = ConnectorsPage.List })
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
            if (index > 0) SheetDivider()
            val subtitle = when (connector.kind) {
                ConnectorDescriptor.Kind.RemoteMcp -> connector.toolPolicies.size.let { if (it == 1) "1 tool" else "$it tools" }
                else -> ConnectorPolicyText.label(ConnectorPolicyText.currentPolicy(connector, configuration))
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

/** Permission for one connector: `Never / Ask each time / Always`, or per tool for remote servers. */
@Composable
public fun ConnectorDetailView(connectorId: String, session: ChatSession, configuration: OpenChatConfiguration, onBack: () -> Unit) {
    val theme = LocalChatTheme.current
    val connector = configuration.preferences.connectors.firstOrNull { it.id == connectorId }
    fun applyPolicies() {
        session.capabilities = configuration.makeCapabilityRegistry()
    }
    SheetScaffold(connector?.displayName ?: "Connector", onBack, isPushed = true) {
        if (connector == null) {
            SheetSection { SheetRow(title = "This connector was removed.") }
            return@SheetScaffold
        }
        Text(connector.summary, style = theme.captionStyle, modifier = Modifier.padding(horizontal = 4.dp))
        when (connector.kind) {
            ConnectorDescriptor.Kind.BuiltIn, ConnectorDescriptor.Kind.PlatformFramework -> {
                val current = ConnectorPolicyText.currentPolicy(connector, configuration)
                SheetSection(title = "Permission") {
                    listOf(ApprovalPolicy.Never, ApprovalPolicy.Ask, ApprovalPolicy.AlwaysAllow).forEachIndexed { index, policy ->
                        if (index > 0) SheetDivider()
                        SheetRow(
                            title = ConnectorPolicyText.label(policy),
                            onClick = {
                                configuration.preferences.setConnectorPolicy(policy, connector.id)
                                applyPolicies()
                            },
                        ) { SelectionCheckmark(policy == current) }
                    }
                }
            }
            ConnectorDescriptor.Kind.RemoteMcp -> SheetSection(title = "Tools") {
                if (connector.toolPolicies.isEmpty()) {
                    SheetRow(title = "This server hasn't listed any tools.")
                } else {
                    connector.toolPolicies.forEachIndexed { index, tool ->
                        if (index > 0) SheetDivider()
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(tool.displayName, style = theme.bodyStyle)
                            SegmentedPicker(
                                options = listOf(ApprovalPolicy.AlwaysAllow, ApprovalPolicy.Ask, ApprovalPolicy.Never),
                                selected = connector.policy(tool.toolName) ?: tool.policy,
                                label = ConnectorPolicyText::shortLabel,
                                onSelect = { policy ->
                                    configuration.preferences.setToolPolicy(policy, connector.id, tool.toolName)
                                    applyPolicies()
                                },
                            )
                        }
                    }
                }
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
