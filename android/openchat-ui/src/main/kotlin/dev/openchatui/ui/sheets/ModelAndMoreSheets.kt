package dev.openchatui.ui.sheets

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionCommand
import dev.openchatui.models.ConnectorDescriptor
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.ui.foundation.DisclosureChevron
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.PermissionMode
import dev.openchatui.ui.foundation.SegmentedPicker
import dev.openchatui.ui.foundation.SelectionCheckmark
import dev.openchatui.ui.foundation.SheetDivider
import dev.openchatui.ui.foundation.SheetRow
import dev.openchatui.ui.foundation.SheetScaffold
import dev.openchatui.ui.foundation.SheetSection
import dev.openchatui.ui.foundation.ThemedSwitch

/** "Model" sheet: model list with one-line descriptions, then the Effort picker. */
@Composable
public fun ModelSelectorSheet(session: ChatSession, configuration: OpenChatConfiguration, onClose: () -> Unit) {
    val sessionConfiguration by session.configuration.collectAsState()
    val selectedModelId = sessionConfiguration.model
    val selectedModel = configuration.model(selectedModelId)
    SheetScaffold("Model", onClose) {
        SheetSection {
            configuration.availableModels.forEachIndexed { index, model ->
                if (index > 0) SheetDivider()
                SheetRow(
                    title = model.displayName,
                    subtitle = model.summary,
                    onClick = {
                        session.send(ChatSessionCommand.SetModel(model.id))
                        if (!model.supportsReasoning) {
                            session.send(ChatSessionCommand.SetReasoningEffort(null))
                        } else if (sessionConfiguration.reasoningEffort == null && model.defaultReasoningEffort != null) {
                            session.send(ChatSessionCommand.SetReasoningEffort(model.defaultReasoningEffort))
                        }
                    },
                ) { SelectionCheckmark(model.id == selectedModelId) }
            }
        }
        if (selectedModel?.supportsReasoning != false) {
            val effort = (sessionConfiguration.reasoningEffort ?: ReasoningEffort.Medium).let { if (it == ReasoningEffort.None) ReasoningEffort.Low else it }
            SheetSection(title = "Effort", footer = "Higher effort thinks longer before answering.") {
                SegmentedPicker(
                    options = listOf(ReasoningEffort.Low, ReasoningEffort.Medium, ReasoningEffort.High),
                    selected = effort,
                    label = { it.displayName },
                    onSelect = { session.send(ChatSessionCommand.SetReasoningEffort(it)) },
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

/** "More" sheet: Research and Memory toggles, then Permission and Devices. */
@Composable
public fun MoreOptionsSheet(session: ChatSession, configuration: OpenChatConfiguration, onClose: () -> Unit) {
    val brand = LocalChatBrand.current
    val preferences = configuration.preferences
    var showsDevices by rememberSaveable { mutableStateOf(false) }
    if (showsDevices) {
        DevicesPage(configuration, onBack = { showsDevices = false })
        return
    }
    SheetScaffold("More", onClose) {
        SheetSection {
            SheetRow(
                title = "Research",
                icon = OpenChatIcons.Research,
                subtitle = if (configuration.features.research) "Searches more sources before answering." else "Not available in this app.",
            ) {
                ThemedSwitch(preferences.isResearchEnabled, { preferences.isResearchEnabled = it }, "Research", enabled = configuration.features.research)
            }
            SheetDivider()
            SheetRow(
                title = "Memory",
                icon = OpenChatIcons.Memory,
                subtitle = if (configuration.features.memory) "${brand.assistantName} can use details from past chats." else "Not available in this app.",
            ) {
                ThemedSwitch(preferences.isMemoryEnabled, { preferences.isMemoryEnabled = it }, "Memory", enabled = configuration.features.memory)
            }
        }
        SheetSection {
            SheetRow(
                title = "Permission",
                icon = OpenChatIcons.Permission,
                subtitle = if (preferences.permissionMode == PermissionMode.Auto) "Tools follow their own settings." else "Ask before any tool runs.",
            )
            SegmentedPicker(
                options = PermissionMode.entries,
                selected = preferences.permissionMode,
                label = { it.displayName },
                onSelect = { mode ->
                    preferences.permissionMode = mode
                    session.capabilities = configuration.makeCapabilityRegistry()
                },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            )
            SheetDivider()
            SheetRow(
                title = "Devices",
                icon = OpenChatIcons.Device,
                subtitle = "Connectors that use data on this device",
                onClick = { showsDevices = true },
            ) { DisclosureChevron() }
        }
    }
}

/** On-device connectors and their current permission. */
@Composable
private fun DevicesPage(configuration: OpenChatConfiguration, onBack: () -> Unit) {
    val connectors = configuration.preferences.connectors.filter { it.kind == ConnectorDescriptor.Kind.PlatformFramework }
    SheetScaffold("Devices", onBack, isPushed = true) {
        if (connectors.isEmpty()) {
            SheetSection {
                SheetRow(title = "No device connectors", subtitle = "This app doesn't use data from this device.")
            }
        } else {
            SheetSection(title = "On this device", footer = "Change permissions in Connectors.") {
                connectors.forEachIndexed { index, connector ->
                    if (index > 0) SheetDivider()
                    SheetRow(
                        title = connector.displayName,
                        icon = OpenChatIcons.named(connector.systemImage),
                        subtitle = ConnectorPolicyText.label(ConnectorPolicyText.currentPolicy(connector, configuration)),
                    )
                }
            }
        }
    }
}
