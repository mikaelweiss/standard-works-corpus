package dev.openchatui.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionCommand
import dev.openchatui.models.ConnectorDescriptor
import dev.openchatui.models.ModelDescriptor
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.ui.foundation.DisclosureChevron
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.warningColor
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.bodyStyle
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

/** "Model" sheet: featured models with one-line descriptions, the selected model's effort levels, and a More models page for the rest. */
@Composable
public fun ModelSelectorSheet(session: ChatSession, configuration: OpenChatConfiguration, onClose: () -> Unit) {
    val sessionConfiguration by session.configuration.collectAsState()
    val selectedModel = configuration.model(sessionConfiguration.model)
    val featured = configuration.availableModels.filter { it.isFeatured }
    val others = configuration.availableModels.filterNot { it.isFeatured }
    var showsMoreModels by rememberSaveable { mutableStateOf(false) }
    if (showsMoreModels) {
        SheetScaffold("More models", onClose = { showsMoreModels = false }, isPushed = true) {
            SheetSection { ModelRows(others, session, sessionConfiguration.model) }
        }
        return
    }
    SheetScaffold("Model", onClose) {
        SheetSection { ModelRows(featured, session, sessionConfiguration.model) }
        if (selectedModel != null && selectedModel.supportsReasoning && selectedModel.reasoningEfforts.isNotEmpty()) {
            val current = ModelPicker.currentEffort(sessionConfiguration.reasoningEffort, selectedModel)
            SheetSection(title = "Effort", footer = "Higher effort gives more thorough answers but takes longer.") {
                selectedModel.reasoningEfforts.forEachIndexed { index, effort ->
                    if (index > 0) SheetDivider()
                    EffortRow(
                        effort = effort,
                        isRecommended = effort == selectedModel.startingEffort,
                        warning = selectedModel.effortWarnings[effort],
                        isSelected = effort == current,
                        onClick = { session.send(ChatSessionCommand.SetReasoningEffort(effort)) },
                    )
                }
            }
        }
        if (others.isNotEmpty()) {
            SheetSection {
                SheetRow(title = "More models", onClick = { showsMoreModels = true }) { DisclosureChevron() }
            }
        }
    }
}

/** Selecting a model and reading its effort, shared by the Model and More models pages. */
internal object ModelPicker {
    fun select(model: ModelDescriptor, session: ChatSession) {
        session.send(ChatSessionCommand.SetModel(model.id))
        if (!model.supportsReasoning) {
            session.send(ChatSessionCommand.SetReasoningEffort(null))
            return
        }
        val current = session.configuration.value.reasoningEffort
        if (current != null && current in model.reasoningEfforts) return
        session.send(ChatSessionCommand.SetReasoningEffort(model.startingEffort))
    }

    /** The session's effort if this model accepts it, else the model's default. */
    fun currentEffort(sessionEffort: ReasoningEffort?, model: ModelDescriptor): ReasoningEffort =
        sessionEffort?.takeIf { it in model.reasoningEfforts } ?: model.startingEffort ?: ReasoningEffort.Medium
}

/** Model rows: name, description or notice, and a checkmark on the selected one. */
@Composable
private fun ModelRows(models: List<ModelDescriptor>, session: ChatSession, selectedId: String) {
    models.forEachIndexed { index, model ->
        if (index > 0) SheetDivider()
        SheetRow(
            title = model.displayName,
            subtitle = model.notice ?: model.summary,
            onClick = { ModelPicker.select(model, session) },
        ) { SelectionCheckmark(model.id == selectedId) }
    }
}

@Composable
private fun EffortRow(effort: ReasoningEffort, isRecommended: Boolean, warning: String?, isSelected: Boolean, onClick: () -> Unit) {
    val theme = LocalChatTheme.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(effort.displayName, style = theme.bodyStyle)
        if (isRecommended) {
            Text(
                "Recommended",
                style = theme.captionStyle.copy(color = theme.secondaryTextColor, fontWeight = FontWeight.Medium),
                modifier = Modifier.background(theme.elevatedSurfaceColor, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (warning != null) {
            Row(
                Modifier.background(theme.warningColor.copy(alpha = 0.15f), CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(OpenChatIcons.Warning, contentDescription = null, tint = theme.warningColor, modifier = Modifier.size(12.dp))
                Text(warning, style = theme.captionStyle.copy(color = theme.warningColor, fontWeight = FontWeight.Medium))
            }
        }
        Spacer(Modifier.weight(1f))
        SelectionCheckmark(isSelected)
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
